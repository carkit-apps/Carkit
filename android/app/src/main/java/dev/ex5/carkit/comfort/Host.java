package dev.ex5.carkit.comfort;

/** 0.9.0: what the three Comfort rules ask of the service around them (ComfortModule; a pretend one in the tests). */
public interface Host {
    /** Wall clock, ms. */
    long now();
    void log(String line);
    /**
     * Sends one write, if ComfortWrites has it in its list and the car's value now can be read; logged with that value.
     * False: not sent.
     */
    boolean write(int prop, int area, int value, String why);
}
