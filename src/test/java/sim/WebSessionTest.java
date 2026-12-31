package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static sim.Check.*;

/** The web UI's session (load / step / undo / reset / state JSON), on the JVM. */
public class WebSessionTest {

    private static String example(String file) throws IOException {
        return Files.readString(Path.of("config", "tutorial", file));
    }

    private static boolean has(String s, String... parts) {
        for (String p : parts) if (!s.contains(p)) return false;
        return true;
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== WebSessionTest ===");
        WebSession s = new WebSession();
        check("before any load: not loaded, state says so, step/undo/reset do nothing",
                !s.isLoaded() && s.state().equals("{\"loaded\":false}") && s.step(5) == 0 && !s.undo()
                        && s.stepList() == 0);
        s.reset();

        // --- load ---
        String bad = s.load("registers: [\n");
        check("syntax error: ok false, message, line 2 (" + bad + ")",
                has(bad, "\"ok\":false", "Machine load failed", "\"line\":2"));
        String dup = s.load("registers: []\nregisters: []\n");
        check("duplicate key: line of the duplicate", has(dup, "\"ok\":false", "\"line\":2"));
        String noLine = s.load("registers:\n  - {name: A, size: 1}\nmicrocode:\n  1: [{type: Nope}]\n");
        check("semantic error: ok false, line null", has(noLine, "\"ok\":false", "unknown micro-op type", "\"line\":null"));
        check("a failed first load leaves nothing loaded", !s.isLoaded());

        check("good load: ok true", s.load(example("01-counter.yaml")).equals("{\"ok\":true}"));
        String st = s.state();
        check("state has name, endianness, registers with bytes and prev, flag values, memory",
                has(st, "\"name\":\"Counter\"", "\"endianness\":\"BIG\"", "\"ir\":\"IR\"",
                        "{\"name\":\"A\",\"declared\":1,\"bytes\":[254],\"prev\":[254],\"hidden\":false}",
                        "\"flags\":[false,false,false]", "[[0],[1]]",
                        "\"halted\":false", "\"fault\":null", "\"current\":null", "\"steps\":\"0\"", "\"undo\":0",
                        "\"instrAt\":null"));
        String info = s.info();
        check("info has the flag definitions, microcode and fetch registers",
                has(info, "{\"name\":\"Z\",\"expr\":\"!(A.0", "\"reg\":\"F\",\"bit\":6}",
                        "{\"key\":[],\"ops\":[\"FetchNext pc=PC ir=IR\"]}", "\"pcs\":[\"PC\"]"));

        String failed = s.load("cpu: {endianness: SIDEWAYS}\n");
        check("a failed load keeps the current machine", has(failed, "\"ok\":false") && s.state().equals(st));

        // --- step / stepList / undo / reset ---
        check("stepList on the fetch list runs 1 op", s.stepList() == 1);
        check("stepList on INC runs its 4 ops", s.stepList() == 4);
        st = s.state();
        check("after one instruction: A=FF, 5 steps, 5 undo snapshots, last op ClearIR",
                has(st, "\"name\":\"A\",\"declared\":1,\"bytes\":[255]", "\"steps\":\"5\"", "\"undo\":5",
                        "\"lastOp\":\"ClearIR ir=IR\""));
        s.step(2);
        check("mid-list state shows the current instruction, its ops and the next index",
                has(s.state(), "\"current\":{\"instruction\":[1],\"next\":1,\"ops\":[\"IncReg reg=A\",\"Flag name=Z\""));
        check("undo goes back one micro-op at a time", s.undo() && s.undo() && s.state().equals(st));
        s.reset();
        check("reset: back to the loaded state with no history", has(s.state(), "\"steps\":\"0\"", "\"undo\":0", "[254]"));
        check("step stops at halt (28 micro-ops for this program)", s.step(1000) == 28 && has(s.state(), "\"halted\":true"));
        check("step after halt runs nothing", s.step(10) == 0 && s.stepList() == 0);

        // --- faults ---
        s.load(example("06-decode-fault.yaml"));
        s.step(1000);
        String f = s.state();
        check("a fault is reported with its kind and message, and halts",
                has(f, "\"halted\":true", "\"fault\":{\"kind\":\"DECODE\",\"message\":\"CPU decode fault: No microcode for IR 42H\"}"));
        check("undo after a fault clears it and un-halts", s.undo() && has(s.state(), "\"fault\":null", "\"halted\":false"));
        s.step(1);
        check("stepping into it again reports it again", has(s.state(), "\"kind\":\"DECODE\""));

        // --- history limit ---
        s.load("registers:\n  - {name: IR, size: 0}\n  - {name: A, size: 1}\nmicrocode:\n  []: [{type: IncReg, reg: A}]\n");
        check("a machine that never halts runs exactly maxOps", s.step(WebSession.HISTORY_LIMIT + 5) == WebSession.HISTORY_LIMIT + 5);
        check("history is capped at HISTORY_LIMIT", has(s.state(), "\"undo\":" + WebSession.HISTORY_LIMIT + ","));
        check("stepList on a never-ending loop of one-op lists still returns", s.stepList() == 1);

        // --- memory order ---
        s.load("cpu: {endianness: LITTLE}\nregisters:\n  - {name: PC, size: 2}\n  - {name: IR, size: 0}\n"
                + "microcode:\n  []: [{type: FetchNext, pc: PC, ir: IR}]\n"
                + "memory:\n  - {at: [0x00, 0x01], cells: [3]}\n  - {at: [0xFF, 0x00], cells: [2]}\n  - {at: [0x01, 0x00], cells: [1]}\n");
        check("memory is listed by numeric address (LITTLE: 0001, 00FF, 0100)",
                has(s.state(), "\"memory\":[[[1,0],[1]],[[255,0],[2]],[[0,1],[3]]]"));
        check("unsigned reads per endianness", WebSession.unsigned(buf(0x01, 0x02), Endianness.BIG).intValue() == 0x0102
                && WebSession.unsigned(buf(0x01, 0x02), Endianness.LITTLE).intValue() == 0x0201
                && WebSession.unsigned(buf(0xFF), Endianness.BIG).intValue() == 255
                && WebSession.unsigned(buf(), Endianness.BIG).signum() == 0);

        // --- JSON escaping ---
        String esc = new Json().beginObject().key("k\"").str("a\\b\n\t\u0001é").key("n").nul()
                .key("arr").beginArray().num(1).bool(true).str(null).endArray().endObject().toString();
        check("Json escapes quotes, backslashes, newlines, tabs and control chars (" + esc + ")",
                esc.equals("{\"k\\\"\":\"a\\\\b\\n\\t\\u0001é\",\"n\":null,\"arr\":[1,true,null]}"));

        check("errorLine takes the last mark", WebSession.errorLine("x in 'reader', line 1, column 1: y in 'reader', line 3, column 5") == 3
                && WebSession.errorLine("no marks") == null);

        finish("WEBSESSION");
    }
}
