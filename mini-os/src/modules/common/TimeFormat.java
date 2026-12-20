package modules.common;

/**
 * Shared time input/output format for CPU Scheduling and Multiprogramming modules:
 *   - MINUTES: numeric minutes (e.g. 0, 5, 10, 7.5)
 *   - HOURS:   numeric hours (e.g. 0, 0.5, 1.5, 7.4)
 *   - CLOCK:   clock time HH:MM for timestamps (e.g. 08:00, 10:15) and minutes (or HH:MM) for durations
 */
public enum TimeFormat {
    MINUTES("Minutes (min)", "min", "minutes"),
    HOURS("Hours (hr)", "hr", "hours"),
    CLOCK("Time (HH:MM)", "min", "HH:MM");

    public static final double EPS = 1e-6;

    private final String label;
    private final String durationUnit;
    private final String pluralName;

    TimeFormat(String label, String durationUnit, String pluralName) {
        this.label = label;
        this.durationUnit = durationUnit;
        this.pluralName = pluralName;
    }

    public String label() { return label; }
    public String durationUnit() { return durationUnit; }
    public String pluralName() { return pluralName; }
    public boolean isClock() { return this == CLOCK; }

    public static String[] labels() {
        TimeFormat[] vals = values();
        String[] out = new String[vals.length];
        for (int i = 0; i < vals.length; i++) out[i] = vals[i].label;
        return out;
    }

    public static TimeFormat fromLabel(String label) {
        for (TimeFormat f : values()) if (f.label.equals(label)) return f;
        return MINUTES;
    }

    /**
     * Parses a timestamp (AT or Start Time).
     *   - MINUTES / HOURS: non-negative finite number
     *   - CLOCK: HH:MM (or HH:MM.d), 0 <= HH <= 23, 0 <= MM < 60, returned as minutes since 00:00
     */
    public double parseTimestamp(String raw, String what) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) throw new IllegalArgumentException(what + " is blank");
        if (this == CLOCK) {
            if (!s.contains(":")) {
                throw new IllegalArgumentException(what + " (\"" + s
                        + "\") must be in HH:MM format (e.g. 08:00), or switch Time format to Minutes / Hours");
            }
            return parseClockTimestamp(s, what);
        }
        if (s.contains(":")) {
            throw new IllegalArgumentException(what + " (\"" + s
                    + "\") looks like a clock time — switch Time format to Time (HH:MM)");
        }
        double v = parseFinite(s, what);
        if (v < 0) throw new IllegalArgumentException(what + " (" + s + ") is negative — must be 0 or more");
        return v;
    }

    /**
     * Parses a duration (RT, BT, or Round Robin quantum). Must be strictly > 0.
     *   - MINUTES / HOURS: positive finite number
     *   - CLOCK: positive minutes (e.g. 15, 2.5) OR HH:MM duration (e.g. 0:30, 1:15)
     */
    public double parseDuration(String raw, String what) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) throw new IllegalArgumentException(what + " is blank");
        double v;
        if (this == CLOCK && s.contains(":")) {
            v = parseClockDuration(s, what);
        } else {
            if (s.contains(":")) {
                throw new IllegalArgumentException(what + " (\"" + s
                        + "\") looks like HH:MM — switch Time format to Time (HH:MM) or enter a number in " + pluralName);
            }
            v = parseFinite(s, what);
        }
        if (v <= 0) throw new IllegalArgumentException(what + " (" + s + ") must be more than 0");
        return v;
    }

    private static double parseFinite(String s, String what) {
        try {
            double v = Double.parseDouble(s);
            if (!Double.isFinite(v)) throw new NumberFormatException();
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " (\"" + s + "\") is not a valid number");
        }
    }

    private static double parseClockTimestamp(String s, String what) {
        String[] hm = s.split(":", -1);
        if (hm.length != 2 || hm[0].trim().isEmpty() || hm[1].trim().isEmpty()) {
            throw new IllegalArgumentException(what + " (\"" + s + "\") must be HH:MM (e.g. 08:00)");
        }
        try {
            int h = Integer.parseInt(hm[0].trim());
            double m = Double.parseDouble(hm[1].trim());
            if (!Double.isFinite(m) || h < 0 || h > 23 || m < 0 || m >= 60) {
                throw new IllegalArgumentException(what + " (\"" + s + "\") is out of range — use 00:00 to 23:59");
            }
            return h * 60.0 + m;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " (\"" + s + "\") is not a valid HH:MM time (e.g. 08:00)");
        }
    }

    private static double parseClockDuration(String s, String what) {
        String[] hm = s.split(":", -1);
        if (hm.length != 2 || hm[0].trim().isEmpty() || hm[1].trim().isEmpty()) {
            throw new IllegalArgumentException(what + " (\"" + s + "\") must be minutes (e.g. 15) or HH:MM (e.g. 0:15)");
        }
        try {
            int h = Integer.parseInt(hm[0].trim());
            double m = Double.parseDouble(hm[1].trim());
            if (!Double.isFinite(m) || h < 0 || m < 0 || m >= 60) {
                throw new IllegalArgumentException(what + " (\"" + s + "\") is not a valid HH:MM duration");
            }
            return h * 60.0 + m;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " (\"" + s + "\") is not a valid duration (use minutes like 15 or HH:MM like 0:15)");
        }
    }

    /** Formats a timestamp (AT, ST, FT, CT, Start Time, Finish Time, Gantt/Timeline axis marks). */
    public String formatTimestamp(double value) {
        if (this == CLOCK) {
            long tenths = Math.round(value * 10.0);
            if (tenths < 0) tenths = 0;
            long wholeMins = tenths / 10;
            long tenth = tenths % 10;
            long hh = (wholeMins / 60) % 24;
            long mm = wholeMins % 60;
            return tenth == 0
                    ? String.format("%02d:%02d", hh, mm)
                    : String.format("%02d:%02d.%d", hh, mm, tenth);
        }
        return formatNumber(value);
    }

    /** Formats a duration (RT, BT, WT, TAT, ET, HW/J, Quantum). */
    public String formatDuration(double value) {
        return formatNumber(value);
    }

    /** Clean decimal formatting: whole numbers have no ".0", up to 3 decimal places without trailing zeros. */
    public static String formatNumber(double value) {
        if (Math.abs(value) < 1e-9) return "0";
        double rounded = Math.round(value * 1000.0) / 1000.0;
        if (Math.abs(rounded) < 1e-9) return "0";
        if (Math.abs(rounded - Math.rint(rounded)) < 1e-6) {
            return String.format("%d", Math.round(rounded));
        }
        String s = String.format("%.3f", rounded);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
