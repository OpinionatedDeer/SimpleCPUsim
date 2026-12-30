package sim;

/** Minimal JSON text builder for the web bridge (no reflection, so it compiles under TeaVM). */
final class Json {
    private final StringBuilder sb = new StringBuilder();
    // Whether the next value in the current object/array needs a leading comma
    private boolean needComma = false;

    Json beginObject() { value(); sb.append('{'); needComma = false; return this; }
    Json endObject() { sb.append('}'); needComma = true; return this; }
    Json beginArray() { value(); sb.append('['); needComma = false; return this; }
    Json endArray() { sb.append(']'); needComma = true; return this; }

    Json key(String k) {
        value();
        quote(k);
        sb.append(':');
        needComma = false;
        return this;
    }

    Json str(String s) {
        value();
        if (s == null) sb.append("null"); else quote(s);
        needComma = true;
        return this;
    }

    Json num(long n) { value(); sb.append(n); needComma = true; return this; }
    Json bool(boolean b) { value(); sb.append(b); needComma = true; return this; }
    Json nul() { value(); sb.append("null"); needComma = true; return this; }

    /** Unsigned byte values as a JSON array of numbers. */
    Json bytes(Buffer b) {
        beginArray();
        for (int i = 0; i < b.getSize(); i++) num(b.getByte(i) & 0xFF);
        return endArray();
    }

    private void value() {
        if (needComma) sb.append(',');
    }

    private void quote(String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        String hex = Integer.toHexString(c);
                        sb.append("\\u");
                        for (int p = hex.length(); p < 4; p++) sb.append('0');
                        sb.append(hex);
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    @Override
    public String toString() { return sb.toString(); }
}
