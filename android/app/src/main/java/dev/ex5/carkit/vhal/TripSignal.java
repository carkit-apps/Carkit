package dev.ex5.carkit.vhal;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.okhttp.OkHttpChannelBuilder;

/**
 * 0.11.5: the one signal Carkit sends to the car's trip computer: TripRstReq = 3, "ResetTrip2", a new Current Trip. It goes
 * through the head unit's own signal service (gRPC transfer_proto.TransferServer on localhost:40005), which builds the
 * message to the trip computer itself. The vehicle service (40004) cannot ask for it: its trip reset always sends 1, the
 * Tripmeter's.
 *
 * The message is one constant (RESET_CURRENT_TRIP): no other signal and no other value can be sent from here. Before each
 * one, the car's own list of signals must say that this number is TripRstReq and that 3 is ResetTrip2 (check); a car whose
 * list says anything else gets nothing.
 */
public final class TripSignal {
    public static final int PORT = 40005;
    static final File LIST = new File("/vendor/etc/transfers/libapcp/apcp_signal_config.json");
    /** TripRstReq in the car's list. The service knows the signals that can be written by the same number with WRITEABLE set. */
    static final int LISTED_ID = 0x21400007, WRITEABLE = 0x02000000;
    static final String NAME = "TripRstReq", VALUE_NAME = "ResetTrip2";
    static final int VALUE = 3;
    /** Signal{1: {1: 0x23400007, 2: "TripRstReq"}, 3: [3]}. */
    static final byte[] RESET_CURRENT_TRIP = {
            0x0a, 0x12, 0x08, (byte) 0x87, (byte) 0x80, (byte) 0x80, (byte) 0x9a, 0x02,
            0x12, 0x0a, 'T', 'r', 'i', 'p', 'R', 's', 't', 'R', 'e', 'q', 0x1a, 0x01, 0x06 };

    private static final MethodDescriptor<byte[], byte[]> WRITE = MethodDescriptor.<byte[], byte[]>newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName("transfer_proto.TransferServer", "writeSignal"))
            .setRequestMarshaller(VhalClient.Bytes.INSTANCE).setResponseMarshaller(VhalClient.Bytes.INSTANCE).build();

    private TripSignal() { }

    /** Asks for a new Current Trip. Null = the car's service took it, else why not. Waits up to 6 s: not on the main thread. */
    public static String resetCurrentTrip(String host) {
        String no;
        try {
            no = check(new String(Files.readAllBytes(LIST.toPath()), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            no = "the car's list of signals cannot be read (" + e.getClass().getSimpleName() + ")";
        }
        return no != null ? no : write(host, PORT);
    }

    /** Null when the car's list has the signal exactly as Carkit sends it, else what differs. */
    static String check(String list) {
        try {
            JSONArray all = new JSONArray(list);
            for (int i = 0; i < all.length(); i++) {
                JSONObject s = all.optJSONObject(i), id = s == null ? null : s.optJSONObject("id");
                if (id == null || !NAME.equals(id.optString("name"))) continue;
                if (id.optInt("value") != LISTED_ID) return NAME + " has another number in this car (" + id.optInt("value") + ")";
                if (s.optBoolean("readOnly", true)) return NAME + " cannot be written in this car";
                JSONObject def = s.optJSONObject("enumDefine");
                JSONArray items = def == null ? null : def.optJSONArray("items");
                for (int k = 0; items != null && k < items.length(); k++) {
                    JSONObject it = items.optJSONObject(k);
                    if (it != null && it.optInt("value", -1) == VALUE) {
                        return VALUE_NAME.equals(it.optString("name")) ? null : NAME + " 3 is " + it.optString("name") + " in this car, not " + VALUE_NAME;
                    }
                }
                return NAME + " has no value 3 in this car";
            }
            return "this car's list of signals has no " + NAME;
        } catch (JSONException e) {
            return "the car's list of signals cannot be read";
        }
    }

    private static String write(String host, int port) {
        ManagedChannel ch = null;
        try {
            ch = OkHttpChannelBuilder.forAddress(host, port).usePlaintext().build();
            final CountDownLatch done = new CountDownLatch(1);
            final byte[][] answer = { null };
            final Status[] closed = { null };
            ClientCall<byte[], byte[]> call = ch.newCall(WRITE, CallOptions.DEFAULT.withDeadlineAfter(5, TimeUnit.SECONDS));
            call.start(new ClientCall.Listener<byte[]>() {
                @Override public void onMessage(byte[] m) { answer[0] = m; }
                @Override public void onClose(Status s, Metadata t) { closed[0] = s; done.countDown(); }
            }, new Metadata());
            call.sendMessage(RESET_CURRENT_TRIP);
            call.halfClose();
            call.request(2);
            if (!done.await(6, TimeUnit.SECONDS)) return "no answer from the car's signal service";
            if (!closed[0].isOk()) return "the car's signal service: " + closed[0].getCode();
            int code = answer[0] == null ? 0 : Proto.parseStatus(answer[0]);
            return code == 0 ? null : "refused by the car's signal service (" + code + ")";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "stopped";
        } catch (Proto.ProtoException | RuntimeException e) {
            return "the car's signal service: " + e.getClass().getSimpleName();
        } finally {
            if (ch != null) ch.shutdownNow();
        }
    }
}
