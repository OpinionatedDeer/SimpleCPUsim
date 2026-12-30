package sim;

import org.teavm.jso.JSExport;

/**
 * JavaScript entry points (an ES module built by TeaVM: build/generated/teavm/js/sim.js).
 * Each export delegates to one WebSession; all structured results are JSON strings.
 */
public class WebMain {

    private static final WebSession SESSION = new WebSession();

    public static void main(String[] args) {
        // Nothing to start: the page calls the exports
    }

    /** {"ok":true} or {"ok":false,"error":"...","line":N|null}; a failed load keeps the old machine. */
    @JSExport
    public static String load(String yamlText) {
        return SESSION.load(yamlText);
    }

    /** Assemble a program into the loaded machine (see WebSession.assemble). */
    @JSExport
    public static String assemble(String source) {
        return SESSION.assemble(source);
    }

    /** Run up to maxOps micro-ops (stops at halt or fault); returns how many ran. */
    @JSExport
    public static int step(int maxOps) {
        return SESSION.step(maxOps);
    }

    /** Run until the current micro-op list ends; returns how many ran. */
    @JSExport
    public static int stepList() {
        return SESSION.stepList();
    }

    /** Run to the next instruction boundary (see WebSession.stepInstruction); returns how many ran. */
    @JSExport
    public static int stepInstruction() {
        return SESSION.stepInstruction();
    }

    @JSExport
    public static boolean undo() {
        return SESSION.undo();
    }

    @JSExport
    public static void reset() {
        SESSION.reset();
    }

    /** Microcode, flag definitions and fetch registers of the loaded machine (see WebSession.info). */
    @JSExport
    public static String info() {
        return SESSION.info();
    }

    /** The whole visible state as JSON (see WebSession.state). */
    @JSExport
    public static String state() {
        return SESSION.state();
    }
}
