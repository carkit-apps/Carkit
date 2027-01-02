#!/usr/bin/env python3
"""A stand-in for the car's vehicle service, for the emulator tests.

It speaks the same gRPC service as the car (vhal_proto.VehicleServer on port 40004, plain text), as described by the
.proto in Eucalyptus's published DLB Charging source: a stream of property values, a stream to set properties, and a
call that asks for all values. The messages are built with Google's protobuf library from that description, so
the app's hand-written reader and writer are checked against an independent one.

    py -3 -I -X utf8 tests\\fake_vhal.py [--port 40004] [--control 40005]

It listens on 127.0.0.1 only. The emulator reaches it with: adb reverse tcp:40004 tcp:40004

Control, over HTTP on 127.0.0.1:<control> (used by tests\\emulator.ps1):
    GET  /state                      values, every set received, number of open streams
    POST /set?soc=97.5&powerKw=6.9   change values (names below) and send the changes to the streams
    POST /set?carDoor0=1&trunk=2     0.6.2: one index of the door vector (sent whole, as the car does), the tailgate
    POST /reset                      forget the sets received; values back to "parked, not plugged in"
    POST /quiet?names=carState,trunk 0.6.2: leave these out of the answer to "send all values" (a car that sends them only on a change); names= empty: none
    POST /set?um=13                  0.6.8: the car's usage mode as the MCU logs it (0 abandoned, 1 inactive, 2 convenience,
                                     11 active, 13 driving): PWR and TRIP lines go into mcuLog (a window of the last lines)
    POST /trip?does=current|nothing&delay=0        0.6.9: what the flip (TRIP_FUNC_AUTO_RESET_OPTION = 1 while on) does: a new Current
                                     Trip after delay seconds (default), or nothing. A write of TRIP_FUNC_RESET is only recorded
                                     (on the car it resets the Tripmeter; Carkit must never send it)
    POST /mcutick?sec=30             0.6.8: a TRIP line every so many seconds (0 = none; default 30), as the car's about once a minute
    POST /status?gear=1&gearSelection=0   0.8.4: the status sent with these values (0 available, 1 unavailable, 2 error;
                                     names= none: all back to 0), as the car's CURRENT_GEAR is UNAVAILABLE while it is off
    POST /obey?on=1|0                whether a set of the AC switch, the ambient lights, the day/night times, the USB socket,
                                     Parking Comfort, the headlamp switch or TRANSMIT_USAGE_MODE changes the car (default: yes)
    POST /set?notifyInfo=1394,1,0,0  0.8.5: the car's "leaving convenience" popup (NOTIFY_INFO); a set of TRANSMIT_USAGE_MODE = 2
                                     moves the usage mode from 0 or 1 to 2 (the voice assistant's power request)
    POST /set?lock=3                 0.8.6: the central lock as the MCU logs it (LockSts: 1 unlocked, 3 locked): a PWR line with it
                                     goes into mcuLog (and every later PWR line carries it)
    POST /poweroff?delay=3&does=off|nothing   0.8.6: what a set of BCM_FUNC_DISPLAY_ONOFF (0x21207170, the car's power-off)
                                     = 1 does: in usage mode 2, 11 or 13 the usage mode goes to 1 and the low beams off
                                     delay seconds later (default 3; the car took about 7 s), or nothing
    POST /set?climatePower=1         0.8.7: the climate's power as the car remembers it: read (area 5) only in usage modes 2, 11 and 13;
                                     entering one of them brings the last value back; a set of it changes both
    POST /set?seatDriver=2&nap=1     0.8.7: the driver's seat (1 empty, 2 taken), the nap mode
    POST /mode2?sec=60&warn=10       0.8.7: how long the car stays in usage mode 2 after entering it (0 = for ever, the default;
                                     about 29 min on the car): the popup 1394 warn seconds before, then usage mode 1. A
                                     request inside mode 2 changes nothing
    POST /set?lock=3&trig=1          0.9.0: with why it locked (LockTrig: 1 key, 2 handle, 4 speed, 7 phone, 9 walked away; default 9)
    0.9.0, Comfort (COMFORT below): the climate, the front seats and their massage, each with its area. As on the car they are
                                     unavailable (status 1) in usage modes 0 and 1; a set of the massage reads back about 1.1 s
                                     later, the others at once
    POST /quit

    py -3 -I -X utf8 tests\\fake_vhal.py --golden     print reference encodings and exit (for ProtoTest.java)
"""
import argparse
import json
import queue
import sys
import threading
import time
from concurrent import futures
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qsl, urlparse

import grpc
from google.protobuf import descriptor_pb2, descriptor_pool, message_factory

PROPS = {  # name: (property id, kind)
    'soc': (0x2160730E, 'float'),
    'batteryWh': (0x11600309, 'float'),
    'plug': (0x21407289, 'int'),
    'chargeState': (0x2140737E, 'int'),
    'acSwitch': (0x2140766B, 'int'),
    'currentSet': (0x21607272, 'float'),
    'powerKw': (0x21607363, 'float'),
    'currentA': (0x2160728C, 'float'),
    'voltage': (0x2160728B, 'float'),
    'usbMode': (0x21407628, 'int'),      # the USB socket: 0 = ADB, 1 = USB sticks; only Carkit's Dealer visit sets it (a set changes it, like the car)
    'ambient': (0x21207164, 'int'),      # the ambient lights, 0 = off, 1 = on (a set changes it, like the car)
    'nightMode': (0x2120764A, 'int'),    # the car's own day/night, 0 = day; the app only reads it
    'headlights': (0x11400E00, 'int'),   # HEADLIGHTS_STATE, 0 = off; the app only reads it
    'customDayTime': (0x21407201, 'int'),    # CUSTOM_DAY_TIME, HHMM (a set changes it, like the car)
    'customNightTime': (0x21407202, 'int'),  # CUSTOM_NIGHT_TIME, HHMM (a set changes it, like the car)
    # read by the Home Assistant bridge only (values as on the car)
    'gear': (0x11400401, 'int'),         # CURRENT_GEAR: 4 = P, 8 = D, 2 = R, 1 = N
    'gearSelection': (0x11400400, 'int'),
    'outsideTemp': (0x216072CC, 'float'),  # 0.8.7: the outside temperature, degrees C (ENV_OUTSIDE_TEMPERATURE 0x11600703 stays at 25.0)
    'cabinTemp': (0x216072CD, 'float'),
    'rangeKm': (0x216072DA, 'float'),    # the car's range, km
    'odometer': (0x11600204, 'float'),   # PERF_ODOMETER, km
    'speed': (0x11600207, 'float'),      # PERF_VEHICLE_SPEED, m/s
    'doorFL': (0x16400B00, 'int', 1), 'doorFR': (0x16400B00, 'int', 4), 'doorRL': (0x16400B00, 'int', 16), 'doorRR': (0x16400B00, 'int', 64),
    'mcuLog': (0x2110801F, 'string'),    # 0.6.1: the vehicle MCU's text log (a window of recent lines); read by "Unlock again to stop charging"
    'lockFL': (0x16200B02, 'int', 1), 'lockFR': (0x16200B02, 'int', 4), 'lockRL': (0x16200B02, 'int', 16), 'lockRR': (0x16200B02, 'int', 64),
    # 0.6.2: the EX5's own door signal, PAS_FUNC_HPA_CAR_CONFIG_HMI_CAR_STATE, int32 vector of 14 (index 0 driver, 1 front
    # passenger, 2 rear left, 3 rear right, 4 bonnet, 5 boot: 1 open, 2 closed, 0 unknown; then mirrors and lights).
    # Set as carState=2,1,2,... or one door at a time with carDoor<index>=<value> (carDoor0=1: the driver's door opens).
    'carState': (0x214174A3, 'ints'),
    'trunk': (0x214073BC, 'int'),        # 0.6.2: BCM_FUNC_TRUNK_DOOR_STATUS: 1 fully closed, 2 moving up, 5 fully open, 6 moving down, 9 half closed
    # The vehicle service's usage mode (0x2140751C: 1 abandoned, 2 inactive, 3 convenience, 4 active, 5 driving), 0.8.7: it
    # goes along with the MCU log ('um', below). The trip computer: TRIP_DI_TOTAL_DISTANCE (km) / _DURATION (s), area 1 the Tripmeter
    # ("Subtotal"), area 2 the Current Trip, and its two writable properties. As on the car the trip properties read
    # UNAVAILABLE (status 1) only while the car is abandoned (usage mode 0).
    'usage': (0x2140751C, 'int'),
    'tripSub': (0x24607385, 'float', 1), 'tripCur': (0x24607385, 'float', 2),
    'tripSubS': (0x24407386, 'int', 1), 'tripCurS': (0x24407386, 'int', 2),
    'tripReset': (0x212072A8, 'int'),    # TRIP_FUNC_RESET
    'tripAutoOption': (0x214072A9, 'int'),   # TRIP_FUNC_AUTO_RESET_OPTION (3 on the car)
    # 0.8.0, "Keep the car awake at home": Parking Comfort (1 = hold the car awake, as the stock Camping mode) and the
    # headlamp switch (0 = off, 3 = Auto); a set changes both, like the car (with /obey?on=0 nothing changes)
    'parkingComfort': (0x21207626, 'int'),
    'headlamp': (0x21407016, 'int'),
    # 0.8.5: TRANSMIT_USAGE_MODE (write only; a set of 2 moves the usage mode from 0 or 1 to 2, as on the car
    # with /obey?on=0 nothing changes) and NOTIFY_INFO {notifyID, notifyStatus, 0, 0} (POST /set?notifyInfo=1394,1,0,0
    # is the car's "leaving convenience" warning)
    'transmitUsageMode': (0x2140764E, 'int'),
    'notifyInfo': (0x214173CE, 'ints'),
    # 0.8.6: BCM_FUNC_DISPLAY_ONOFF, the car's own power-off (boolean, written as int 1): see POST /poweroff
    'powerOff': (0x21207170, 'int'),
    # 0.8.7: the climate's power (area 5), the driver's seat (area 1), the nap mode
    'centralLock': (0x21207040, 'int'),  # 0.12.0: SETTING_FUNC_CENTRAL_LOCK: 1 locked; a set of it locks or unlocks (goes along with 'lock')
    'climatePower': (0x15200510, 'int', 5), 'seatDriver': (0x25407500, 'int', 1), 'nap': (0x212072B9, 'int'),
}
# 0.9.0: what else the Comfort page reads and writes (values as on the car)
COMFORT = {
    'rapidCooling': (0x21207677, 'int'),
    'acOn': (0x15200505, 'int', 117), 'maxAc': (0x15200506, 'int', 117), 'recircOn': (0x15200508, 'int', 117),
    'climateAuto': (0x1520050A, 'int', 1), 'setTemp': (0x15600503, 'float', 1),
    'fan': (0x15400500, 'int', 5), 'fanAll': (0x15400500, 'int', 117),
    'recircMode': (0x25407673, 'int', 1),
    'ventDriver': (0x15400513, 'int', 1), 'ventPassenger': (0x15400513, 'int', 4),
    'heatDriver': (0x1540050B, 'int', 1), 'heatPassenger': (0x1540050B, 'int', 4),
    'windowFL': (0x13400BC0, 'int', 16), 'windowFR': (0x13400BC0, 'int', 64),
    'windowRL': (0x13400BC0, 'int', 256), 'windowRR': (0x13400BC0, 'int', 1024),
    'seatPassenger': (0x25407500, 'int', 4),                                             # 1 empty, 2 occupied
    'beltDriver': (0x254074EE, 'int', 1), 'beltPassenger': (0x254074EE, 'int', 4),       # 1 buckled (right only in mode 13)
    'massageDriver': (0x252070CD, 'int', 1), 'massagePassenger': (0x252070CD, 'int', 4),
    'strengthDriver': (0x254070CA, 'int', 1), 'strengthPassenger': (0x254070CA, 'int', 4),
    'programmeDriver': (0x254070CE, 'int', 1), 'programmePassenger': (0x254070CE, 'int', 4),
}
PROPS.update(COMFORT)
COMFORT_PARKED = {'rapidCooling': 0, 'acOn': 0, 'maxAc': 0, 'recircOn': 0, 'climateAuto': 1, 'setTemp': 21.0, 'fan': 0, 'fanAll': 0, 'recircMode': 0,
                  'ventDriver': 0, 'ventPassenger': 0, 'heatDriver': 0, 'heatPassenger': 0, 'windowFL': 0, 'windowFR': 0, 'windowRL': 0, 'windowRR': 0,
                  'seatPassenger': 1, 'beltDriver': 1, 'beltPassenger': 1, 'massageDriver': 0, 'massagePassenger': 0, 'strengthDriver': 1,
                  'strengthPassenger': 1, 'programmeDriver': 2, 'programmePassenger': 5}
# unavailable in usage modes 0 and 1 (as climatePower)
COMFORT_AWAKE = ('rapidCooling', 'acOn', 'maxAc', 'recircOn', 'climateAuto', 'setTemp', 'fan', 'fanAll', 'recircMode', 'ventDriver', 'ventPassenger',
                 'heatDriver', 'heatPassenger', 'massageDriver', 'massagePassenger')
UM_SERVICE = {0: 1, 1: 2, 2: 3, 11: 4, 13: 5}      # the MCU's usage mode -> the vehicle service's
TRIP_NAMES = ('tripSub', 'tripCur', 'tripSubS', 'tripCurS', 'tripReset', 'tripAutoOption')
UM_CHANGES = ['mcuLog', 'usage', 'climatePower'] + list(TRIP_NAMES) + list(COMFORT_AWAKE)     # what is sent when the usage mode changes
BY_ID = {}
for _name, _p in PROPS.items():
    BY_ID.setdefault(_p[0], (_name, _p[1]))
BY_AREA = {(_p[0], _p[2]): _name for _name, _p in PROPS.items() if len(_p) > 2}
PARKED = {'soc': 80.0, 'batteryWh': 48176.0, 'plug': 10, 'chargeState': 0, 'acSwitch': 1, 'currentSet': 32.0,
          'powerKw': 0.0, 'currentA': 0.0, 'voltage': 0.0, 'usbMode': 1,
          'ambient': 0, 'nightMode': 0, 'headlights': 0, 'customDayTime': 700, 'customNightTime': 1900,
          'gear': 4, 'gearSelection': 4, 'outsideTemp': 25.0, 'cabinTemp': 21.0, 'rangeKm': 430.0, 'odometer': 3132.0, 'speed': 0.0,
          'doorFL': 0, 'doorFR': 0, 'doorRL': 0, 'doorRR': 0, 'lockFL': 1, 'lockFR': 1, 'lockRL': 1, 'lockRR': 1, 'mcuLog': '',
          'carState': [2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0], 'trunk': 1,
          'usage': 3, 'tripSub': 3139.8, 'tripCur': 7.5, 'tripSubS': 482914, 'tripCurS': 870, 'tripReset': 0, 'tripAutoOption': 3,
          'parkingComfort': 0, 'headlamp': 3, 'transmitUsageMode': 0, 'notifyInfo': [928, 0, 0, 0], 'powerOff': 0,
          'climatePower': 0, 'seatDriver': 1, 'nap': 0, 'centralLock': 0}
PARKED.update(COMFORT_PARKED)


def build_messages():
    """The messages of DLB Charging's vhal.proto (proto3), built without a code generator."""
    f = descriptor_pb2.FileDescriptorProto(name='vhal.proto', package='vhal_proto', syntax='proto3')
    T = descriptor_pb2.FieldDescriptorProto
    v = f.message_type.add(name='VehiclePropValue')
    for name, number, kind, repeated in [
            ('prop', 1, T.TYPE_INT32, False), ('value_type', 2, T.TYPE_INT32, False), ('timestamp', 3, T.TYPE_INT64, False),
            ('area_id', 4, T.TYPE_INT32, False), ('int32_values', 5, T.TYPE_SINT32, True), ('int64_values', 6, T.TYPE_INT64, True),
            ('float_values', 7, T.TYPE_FLOAT, True), ('string_value', 8, T.TYPE_STRING, False), ('bytes_value', 9, T.TYPE_BYTES, False),
            ('status', 10, T.TYPE_INT32, False)]:
        v.field.add(name=name, number=number, type=kind, label=T.LABEL_REPEATED if repeated else T.LABEL_OPTIONAL)
    w = f.message_type.add(name='WrappedVehiclePropValue')
    w.field.add(name='value', number=1, type=T.TYPE_MESSAGE, type_name='.vhal_proto.VehiclePropValue', label=T.LABEL_OPTIONAL)
    w.field.add(name='update_status', number=2, type=T.TYPE_BOOL, label=T.LABEL_OPTIONAL)
    ws = f.message_type.add(name='WrappedVehiclePropValues')
    ws.field.add(name='values', number=1, type=T.TYPE_MESSAGE, type_name='.vhal_proto.WrappedVehiclePropValue', label=T.LABEL_REPEATED)
    st = f.message_type.add(name='VehicleHalCallStatus')
    st.field.add(name='status_code', number=1, type=T.TYPE_INT32, label=T.LABEL_OPTIONAL)
    pool = descriptor_pool.DescriptorPool()
    pool.Add(f)
    get = lambda n: message_factory.GetMessageClass(pool.FindMessageTypeByName('vhal_proto.' + n))
    return get('VehiclePropValue'), get('WrappedVehiclePropValue'), get('WrappedVehiclePropValues'), get('VehicleHalCallStatus')


Value, Wrapped, WrappedBatch, CallStatus = build_messages()


def wrapped(pid, kind, value, area=0, status=0):
    w = Wrapped()
    w.value.prop = pid
    if area:
        w.value.area_id = area
    if status:
        w.value.status = status
    if kind == 'int':
        w.value.int32_values.append(int(value))
    elif kind == 'ints':
        w.value.int32_values.extend(int(x) for x in value)
    elif kind == 'string':
        w.value.string_value = str(value)
    else:
        w.value.float_values.append(float(value))
    return w


class Car:
    def __init__(self):
        self.lock = threading.Lock()
        self.values = {k: (list(v) if isinstance(v, list) else v) for k, v in PARKED.items()}
        self.sets = []          # every SetProperty message received
        self.streams = []       # one queue per open property stream
        self.clients = []       # client_id of every call seen
        self.send_all_calls = 0
        self.obey = True
        self.quiet = set()      # 0.6.2: names left out of the answer to "send all values" (POST /quiet)
        self.charging_power = 0.0   # what powerKw goes back to when the AC switch is set to 1
        self.trip_does = 'current'    # 0.6.9: what the flip does (POST /trip): a new Current Trip, or nothing
        self.trip_delay = 0.0
        self.quiet = {'tripAutoOption', 'tripReset', 'transmitUsageMode'}   # kept quiet (TRANSMIT_USAGE_MODE is write only): not yet seen whether the car sends these two over this service (Carkit had the wrong ids up to 0.6.9)
        self.um = 2                 # 0.6.8: the usage mode in the MCU log (raw: 0, 1, 2, 11, 13)
        self.status = {}            # 0.8.4: a status other than 0 for some values (POST /status)
        self.mcu_lines = []         # the window of recent MCU lines (mcuLog)
        self.mcu_t0 = time.time()
        self.ntt = 0                # MCU time (0.1 s) the car last left driving
        self.tick_sec = 30
        self.lock_trig = 9          # 0.9.0: LockTrig, why it last locked or unlocked; every later line repeats it
        self.lock_sts = 1           # 0.8.6: LockSts in the PWR lines (1 unlocked, 3 locked)
        self.power_off_does = 'off'   # 0.8.6: what a set of powerOff = 1 does (POST /poweroff)
        self.power_off_delay = 3.0
        self.quiet.add('powerOff')
        self.mode2_sec = 0.0        # 0.8.7: POST /mode2
        self.um_log = []            # 0.8.7: [time, usage mode] of every change (in GET /state)
        self.mode2_warn = 10.0
        self.mode2_at = time.time()
        self.warned = False

    def batch(self, names):
        b = WrappedBatch()
        for n in names:
            pid, kind = PROPS[n][0], PROPS[n][1]
            area = PROPS[n][2] if len(PROPS[n]) > 2 else 0
            status = self.status.get(n, 1 if (n in TRIP_NAMES and self.um == 0) or ((n == 'climatePower' or n in COMFORT_AWAKE) and self.um not in (2, 11, 13)) else 0)
            b.values.append(wrapped(pid, kind, self.values[n], area, status))
        return b.SerializeToString()

    def push(self, names):
        if not names:
            return
        data = self.batch(names)
        for q in list(self.streams):
            q.put(data)

    def carti(self):
        return 325000000 + int((time.time() - self.mcu_t0) * 10)

    def mcu_line(self, text):
        """One MCU log line, stamped as the car does ("01-08 18:14:18 800328:..."), into the window. Lock held."""
        ms = int((time.time() - self.mcu_t0) * 1000) + 100000
        self.mcu_lines.append(time.strftime('%m-%d %H:%M:%S') + f' {ms}:{text}')
        del self.mcu_lines[:-12]
        self.values['mcuLog'] = '\n'.join(self.mcu_lines) + '\n'

    def trip_line(self):
        um = self.um
        self.mcu_line(f'TRIP:DBG:UM{um}->{um},1,Carti1,{self.carti()},NTT{self.ntt},40,NewTrip0->0,Fuel:0->0,0,0,ReChar:0->0,TC:0,0,0,FrS:0,Fb:0,DC:0,CC:228,4,1')

    def set_um(self, um):
        """0.6.8: the usage mode changes: a PWR line and a TRIP line, as the car's MCU writes them. Lock held."""
        was = self.um
        self.um = um
        self.values['usage'] = UM_SERVICE.get(um, 0)
        if (was in (0, 1)) != (um in (0, 1)):       # 0.9.0: the massage and rapid cooling end with the car
            self.values.update(massageDriver=0, massagePassenger=0, rapidCooling=0)
        self.um_log.append([time.time(), um])
        if um == 2 and was != 2:
            self.mode2_at = time.time()
            self.warned = False
        if was == 13 and um != 13:
            self.ntt = self.carti()
        self.mcu_line(f'PWR:DBG:[InputMsgChange_0]UM={um},CM=0,HvBatt=0,Disp=800,DrvrPf=0,Door=2,Chrg=0,ChgStsUB_Tri=0,LockSts={self.lock_sts},LockTrig={self.lock_trig},')
        self.trip_line()

    def ticker(self, stop):
        last = time.time()
        while not stop.wait(1.0):
            with self.lock:
                left = self.mode2_at + self.mode2_sec - time.time()
                if self.mode2_sec > 0 and self.um == 2 and left <= 0:
                    self.values['notifyInfo'] = [1394, 0, 0, 0]
                    self.set_um(1)
                    self.push(['notifyInfo'] + UM_CHANGES)
                elif self.mode2_sec > 0 and self.um == 2 and left <= self.mode2_warn and not self.warned:
                    self.warned = True
                    self.values['notifyInfo'] = [1394, 1, 0, 0]
                    self.push(['notifyInfo'])
            if self.tick_sec > 0 and time.time() - last >= self.tick_sec:
                last = time.time()
                with self.lock:
                    self.trip_line()
                    self.push(['mcuLog'])

    def change(self, updates):
        with self.lock:
            changed = []
            trig = updates.pop('trig', None)
            if 'lock' in updates:
                self.lock_sts = int(float(updates.pop('lock')))
                self.lock_trig = int(trig or 9)
                self.values['centralLock'] = 1 if self.lock_sts == 3 else 0
                self.mcu_line(f'PWR:DBG:[InputMsgChange_0]UM={self.um},CM=0,HvBatt=0,Disp=800,DrvrPf=0,Door=2,Chrg=0,ChgStsUB_Tri=0,LockSts={self.lock_sts},LockTrig={self.lock_trig},')
                changed += ['mcuLog', 'centralLock']
            if 'um' in updates:
                self.set_um(int(float(updates.pop('um'))))
                changed += UM_CHANGES
            for n, val in updates.items():
                if n.startswith('carDoor'):     # one index of the door vector: carDoor0=1
                    vec = list(self.values['carState'])
                    vec[int(n[7:])] = int(float(val))
                    n, val = 'carState', vec
                kind = PROPS[n][1]
                if kind == 'ints':
                    val = [int(float(x)) for x in val.split(',')] if isinstance(val, str) else list(val)
                else:
                    val = int(float(val)) if kind == 'int' else str(val) if kind == 'string' else float(val)
                self.values[n] = val
                if n not in changed:
                    changed.append(n)
            if 'usage' in changed:
                changed += [n for n in TRIP_NAMES if n not in changed]
            changed = list(dict.fromkeys(changed))
            if 'powerKw' in updates and self.values['powerKw'] > 0:
                self.charging_power = self.values['powerKw']
            self.push(changed)

    def on_set(self, raw, client):
        w = Wrapped()
        w.ParseFromString(raw)
        pid = w.value.prop
        name, kind = BY_ID.get(pid, (hex(pid), '?'))
        name = BY_AREA.get((pid, w.value.area_id), name)
        entry = {'at': time.time(), 'prop': pid, 'name': name, 'ints': list(w.value.int32_values),
                 'floats': list(w.value.float_values), 'areaId': w.value.area_id, 'client': client, 'hex': raw.hex()}
        with self.lock:
            self.sets.append(entry)
            if self.obey and name == 'acSwitch' and entry['ints']:
                on = entry['ints'][0]
                self.values['acSwitch'] = on
                if on == 0:
                    self.values.update(powerKw=0.0, currentA=0.0)
                    # 0.8.4: as the car does: charge state 0, then 25 "stopped by request"
                    if self.values.get('chargeState') in (1, 2):
                        self.values['chargeState'] = 0
                        self.push(['chargeState'])
                        self.values['chargeState'] = 25
                elif on == 1 and self.charging_power > 0 and self.values['plug'] not in (0, 10):
                    # 0.6.1, "Resume charging": charging comes back at the power it had
                    self.values.update(powerKw=self.charging_power, currentA=round(self.charging_power * 1000 / 230, 1))
                    if self.values.get('chargeState') in (0, 25):
                        self.values['chargeState'] = 1
                        self.push(['chargeState'])
                        self.values['chargeState'] = 2
                self.push(['acSwitch', 'powerKw', 'currentA', 'chargeState'])
            elif self.obey and name in ('ambient', 'customDayTime', 'customNightTime', 'usbMode', 'parkingComfort', 'headlamp') and entry['ints']:
                self.values[name] = entry['ints'][0]
                self.push([name])
            elif name == 'transmitUsageMode':
                # 0.8.5: the voice assistant's power request: usage mode 0 or 1 -> 2; never sent back
                if self.obey and entry['ints'] and entry['ints'][0] == 2 and self.um in (0, 1):
                    self.set_um(2)
                    self.push(UM_CHANGES)
            elif name == 'powerOff':
                # 0.8.6: the car's own power-off (usage mode 2 -> 1 within about 7 s, the low beams off
                # at once); available in usage modes 2, 11 and 13 only
                if self.obey and self.power_off_does == 'off' and entry['ints'] and entry['ints'][0] == 1 and self.um in (2, 11, 13):
                    def off():
                        with self.lock:
                            self.values['headlights'] = 0
                            self.set_um(1)
                            self.push(['headlights'] + UM_CHANGES)
                    threading.Timer(self.power_off_delay, off).start()
            elif name == 'centralLock' and self.obey and entry['ints']:
                # 0.12.0: as the car's own lock switch would (LockTrig 3)
                self.lock_sts, self.lock_trig = (3 if entry['ints'][0] else 1), 3
                self.values['centralLock'] = 1 if entry['ints'][0] else 0
                self.mcu_line(f'PWR:DBG:[InputMsgChange_0]UM={self.um},CM=0,HvBatt=0,Disp=800,DrvrPf=0,Door=2,Chrg=0,ChgStsUB_Tri=0,LockSts={self.lock_sts},LockTrig={self.lock_trig},')
                self.push(['centralLock', 'mcuLog'])
            elif name == 'setTemp' and self.obey and entry['floats'] and self.um in (2, 11, 13):
                self.values[name] = entry['floats'][0]
                self.push([name])
            elif name in COMFORT and self.obey and entry['ints'] and self.um in (2, 11, 13):
                def took(n=name, x=entry['ints'][0]):
                    with self.lock:
                        self.values[n] = x
                        self.push([n])
                if name in ('massageDriver', 'massagePassenger'):
                    threading.Timer(1.1, took).start()
                else:
                    self.values[name] = entry['ints'][0]
                    self.push([name])
            elif name == 'climatePower':
                if self.obey and entry['ints'] and entry['areaId'] == 5 and self.um in (2, 11, 13):
                    self.values[name] = entry['ints'][0]
                    self.push([name])
            elif name == 'tripReset':
                pass    # recorded in sets only: the test fails on any (Carkit must never reset the Tripmeter)
            elif self.obey and name == 'tripAutoOption' and entry['ints'] and self.um >= 2:
                # 0.6.9: the option is taken while the car is on; the flip to 1 ("after recharge") makes the pretend car
                # start a new Current Trip trip_delay seconds later (unproven on the real car: the test's choice)
                was = self.values.get('tripAutoOption')
                self.values['tripAutoOption'] = entry['ints'][0]
                if entry['ints'][0] == 1 and was != 1 and self.trip_does == 'current':
                    def new_trip():
                        with self.lock:
                            self.values.update(tripCur=0.0, tripCurS=0)
                            self.push(['tripCur', 'tripCurS'])
                    if self.trip_delay > 0:
                        threading.Timer(self.trip_delay, new_trip).start()
                    else:
                        self.values.update(tripCur=0.0, tripCurS=0)
                        self.push(['tripCur', 'tripCurS'])
        print('set', json.dumps(entry), flush=True)

    def reset(self):
        with self.lock:
            self.sets.clear()
            self.values = {k: (list(v) if isinstance(v, list) else v) for k, v in PARKED.items()}
            self.obey = True
            self.trip_does = 'current'
            self.trip_delay = 0.0
            self.um = 2
            self.status = {}
            self.mcu_lines = []
            self.tick_sec = 30
            self.lock_sts = 1
            self.lock_trig = 9
            self.power_off_does = 'off'
            self.power_off_delay = 3.0
            self.mode2_sec = 0.0
            self.push(list(PROPS))


class Service(grpc.GenericRpcHandler):
    def __init__(self, car):
        self.car = car

    def service(self, details):
        md = dict(details.invocation_metadata or ())
        client = md.get('client_id', '')
        with self.car.lock:
            self.car.clients.append({'method': details.method, 'client_id': client, 'session_id': md.get('session_id', '')})
            del self.car.clients[:-40]
        if details.method == '/vhal_proto.VehicleServer/StartPropertyValuesStream':
            return grpc.unary_stream_rpc_method_handler(self.stream)
        if details.method == '/vhal_proto.VehicleServer/SetProperty':
            return grpc.stream_stream_rpc_method_handler(lambda it, ctx: self.set_property(it, ctx, client))
        if details.method == '/vhal_proto.VehicleServer/SendAllPropertyValuesToStream':
            return grpc.unary_unary_rpc_method_handler(self.send_all)
        return None

    def stream(self, request, context):
        q = queue.Queue()
        with self.car.lock:
            self.car.streams.append(q)
        try:
            while context.is_active():
                try:
                    yield q.get(timeout=0.3)
                except queue.Empty:
                    continue
        finally:
            with self.car.lock:
                if q in self.car.streams:
                    self.car.streams.remove(q)

    def set_property(self, requests, context, client):
        for raw in requests:
            self.car.on_set(raw, client)
            yield CallStatus(status_code=0).SerializeToString()

    def send_all(self, request, context):
        with self.car.lock:
            self.car.send_all_calls += 1
            self.car.push([n for n in PROPS if n not in self.car.quiet])
        return b''


def control_server(car, port, stop):
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def reply(self, obj, code=200):
            body = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            if urlparse(self.path).path == '/state':
                with car.lock:
                    self.reply({'values': car.values, 'sets': car.sets, 'streams': len(car.streams), 'sendAllCalls': car.send_all_calls,
                                'clients': car.clients, 'obey': car.obey, 'quiet': sorted(car.quiet), 'tripDoes': car.trip_does, 'um': car.um,
                                'lockSts': car.lock_sts, 'umLog': car.um_log, 'powerOffDoes': car.power_off_does})
            else:
                self.reply({'error': 'unknown'}, 404)

        def do_POST(self):
            u = urlparse(self.path)
            q = dict(parse_qsl(u.query))
            if u.path == '/set':
                bad = [k for k in q if k not in PROPS and k not in ('um', 'lock', 'trig') and not (k.startswith('carDoor') and k[7:].isdigit() and int(k[7:]) < 14)]
                if bad:
                    return self.reply({'error': 'unknown names: ' + ', '.join(bad)}, 400)
                car.change(q)
                self.reply({'ok': True})
            elif u.path == '/reset':
                car.reset()
                self.reply({'ok': True})
            elif u.path == '/quiet':
                car.quiet = set(x for x in q.get('names', '').split(',') if x in PROPS)
                self.reply({'ok': True, 'quiet': sorted(car.quiet)})
            elif u.path == '/trip':
                car.trip_does = q.get('does', 'current')
                car.trip_delay = float(q.get('delay', '0'))
                self.reply({'ok': True, 'does': car.trip_does, 'delay': car.trip_delay})
            elif u.path == '/poweroff':
                car.power_off_does = q.get('does', 'off')
                car.power_off_delay = float(q.get('delay', '3'))
                self.reply({'ok': True, 'does': car.power_off_does, 'delay': car.power_off_delay})
            elif u.path == '/mode2':
                with car.lock:
                    car.mode2_sec = float(q.get('sec', '0'))
                    car.mode2_warn = float(q.get('warn', '10'))
                self.reply({'ok': True, 'sec': car.mode2_sec, 'warn': car.mode2_warn})
            elif u.path == '/mcutick':
                car.tick_sec = float(q.get('sec', '30'))
                self.reply({'ok': True, 'sec': car.tick_sec})
            elif u.path == '/status':
                bad = [k for k in q if k not in PROPS]
                if bad:
                    return self.reply({'error': 'unknown names: ' + ', '.join(bad)}, 400)
                with car.lock:
                    car.status = {k: int(v) for k, v in q.items() if int(v) != 0} if q else {}
                    car.push(list(q.keys()) or list(PROPS.keys()))
                self.reply({'ok': True, 'status': car.status})
            elif u.path == '/obey':
                car.obey = q.get('on', '1') == '1'
                self.reply({'ok': True})
            elif u.path == '/quit':
                self.reply({'ok': True})
                stop.set()
            else:
                self.reply({'error': 'unknown'}, 404)

    httpd = HTTPServer(('127.0.0.1', port), H)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd


def golden():
    """Reference encodings from Google's protobuf library, for app/src/test/.../ProtoTest.java."""
    out = {
        'setInt(acSwitch, 0)': wrapped(0x2140766B, 'int', 0).SerializeToString().hex(),
        'setInt(acSwitch, 1)': wrapped(0x2140766B, 'int', 1).SerializeToString().hex(),
        'setInt(acSwitch, -5)': wrapped(0x2140766B, 'int', -5).SerializeToString().hex(),
        'setInt(-2, 300)': wrapped(-2, 'int', 300).SerializeToString().hex(),
        'setFloat(currentSet, 16.0)': wrapped(0x21607272, 'float', 16.0).SerializeToString().hex(),
        'setInt(climatePower, 0, area 5)': wrapped(0x15200510, 'int', 0, 5).SerializeToString().hex(),
        'setInt(climatePower, 1, area 5)': wrapped(0x15200510, 'int', 1, 5).SerializeToString().hex(),
        'setInt(climatePower, 1, area 117)': wrapped(0x15200510, 'int', 1, 117).SerializeToString().hex(),
        'setInt(climatePower, 1, area 0x20000000)': wrapped(0x15200510, 'int', 1, 0x20000000).SerializeToString().hex(),
    }
    b = WrappedBatch()
    b.values.append(wrapped(0x2160730E, 'float', 97.5))
    b.values.append(wrapped(0x21407289, 'int', 18))
    w = wrapped(0x2140737E, 'int', -3)
    w.value.area_id = 4
    w.value.status = 2
    w.value.timestamp = 1234567890123
    w.value.int32_values.append(7)
    w.value.string_value = 'x'
    w.update_status = True
    b.values.append(w)
    out['batch(soc 97.5, plug 18, chargeState [-3, 7] area 4 status 2)'] = b.SerializeToString().hex()
    for k, val in out.items():
        print(f'{k}\n    {val}')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--port', type=int, default=40004)
    ap.add_argument('--control', type=int, default=40005)
    ap.add_argument('--golden', action='store_true')
    a = ap.parse_args()
    if a.golden:
        return golden()
    car = Car()
    server = grpc.server(futures.ThreadPoolExecutor(max_workers=16))
    server.add_generic_rpc_handlers((Service(car),))
    if server.add_insecure_port(f'127.0.0.1:{a.port}') == 0:
        print(f'port {a.port} is taken', file=sys.stderr)
        return 2
    server.start()
    stop = threading.Event()
    threading.Thread(target=car.ticker, args=(stop,), daemon=True).start()
    httpd = control_server(car, a.control, stop)
    print(f'fake vehicle service on 127.0.0.1:{a.port}, control on 127.0.0.1:{a.control}', flush=True)
    try:
        while not stop.wait(0.5):
            pass
    except KeyboardInterrupt:
        pass
    httpd.shutdown()
    server.stop(0.5)
    return 0


if __name__ == '__main__':
    sys.exit(main())
