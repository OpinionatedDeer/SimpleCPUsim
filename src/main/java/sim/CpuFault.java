package sim;

/**
 * A fault in ControlUnit.step. The CPU is already halted when this is thrown.
 * The kind tells a UI what failed without parsing the message.
 */
public class CpuFault extends RuntimeException {

    public enum Kind {
        /** The instruction register can't be read, or there is no microcode for its contents. */
        DECODE("CPU decode fault"),
        /** A micro-op failed while running (bad register, unmapped memory, bad flag bit, ...). */
        EXECUTE("CPU execution fault");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    private final Kind kind;
    private final String detail;

    CpuFault(Kind kind, String detail, Throwable cause) {
        super(kind.label + ": " + detail, cause);
        this.kind = kind;
        this.detail = detail;
    }

    public Kind getKind() {
        return kind;
    }

    /** The message without the kind's label. */
    public String getDetail() {
        return detail;
    }
}
