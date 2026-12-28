package dev.ex5.carkit.ui;

/** A function's state in one line, for its tile on the overview and the top of its page. */
public final class State {
    public final boolean on;
    public final String text;
    public final int tone;

    public State(boolean on, String text, int tone) { this.on = on; this.text = text; this.tone = tone; }

    public static State of(boolean on, String text, int tone) { return new State(on, text, tone); }
}
