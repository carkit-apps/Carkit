package dev.ex5.carkit.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.TreeSet;

import dev.ex5.carkit.ha.Bridge;

/** 0.12.0: the Home Assistant page lists every entity the bridge has, with the same default. */
public class HaSensorsTest {
    @Test public void the_page_lists_what_the_bridge_has() {
        TreeSet<String> page = new TreeSet<>();
        for (Object[] row : HaSensors.ALL) page.add((String) row[0]);
        assertEquals(new TreeSet<>(java.util.Arrays.asList(Bridge.keys())).toString(), page.toString());
        for (String key : page) assertEquals(key, !Bridge.DEFAULT_OFF.contains(key), Contract.haSensorDefault(key));
    }
}
