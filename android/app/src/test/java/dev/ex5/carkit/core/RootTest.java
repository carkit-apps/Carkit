package dev.ex5.carkit.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 0.11.6: what the head unit's answer to "su 0 id -u" means. */
public class RootTest {
    @Test public void zeroIsRoot() {
        assertEquals(Root.YES, Root.judge("0\n"));
        assertEquals(Root.YES, Root.judge("WARNING: linker: something\n0\r\n"));
    }

    @Test public void aRefusalIsNo() {
        assertEquals(Root.NO, Root.judge("su: cannot run as root in production builds"));
        assertEquals(Root.NO, Root.judge("/system/bin/sh: /system/xbin/su: not found"));
        assertEquals(Root.NO, Root.judge("su: uid 2000 not allowed to su"));
        assertEquals(Root.NO, Root.judge("2000"));      // (it ran, but not as root)
    }

    @Test public void noAnswerIsNotKnown() {
        assertEquals(Root.UNKNOWN, Root.judge(""));
        assertEquals(Root.UNKNOWN, Root.judge(" \n"));
        assertEquals(Root.UNKNOWN, Root.judge(null));
    }

    @Test public void theCommandIsAsBefore() {
        assertEquals("/system/xbin/su 0 sh /x apply 2>&1", Root.as(0, "sh /x apply 2>&1"));
        assertEquals("/system/xbin/su 1001000 id", Root.as(1001000, "id"));
    }

    @Test public void theCarsAnswerIsKeptShort() {
        assertEquals("b", Root.last("a\nb\n"));
        assertEquals(160, Root.last(new String(new char[500]).replace('\0', 'x')).length());
    }
}
