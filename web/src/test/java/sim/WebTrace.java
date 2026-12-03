package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Prints a trace of the exported web API on the JVM. web/parity.mjs prints the same trace from
 * the TeaVM build; `./gradlew :web:parity` diffs them. Keep the two drivers in step.
 *
 * For each input (every example, plus each example cut to a third and two thirds of its lines):
 * the load result, the state before and after every micro-op (up to 300), then the stepList
 * counts after a reset, then the state after undoing everything.
 */
public class WebTrace {

    public static void main(String[] args) throws IOException {
        Path dir = Path.of(args[0]);
        List<String> files = new ArrayList<>();
        for (String line : Files.readAllLines(dir.resolve("index.json"))) {
            String t = line.trim();
            if (t.startsWith("\"")) files.add(t.substring(1, t.indexOf('"', 1)));
        }
        StringBuilder out = new StringBuilder();
        for (String f : files) {
            String text = Files.readString(dir.resolve(f));
            String[] lines = text.split("\n", -1);
            trace(out, f, text);
            for (int part = 1; part <= 2; part++) {
                int n = lines.length * part / 3;
                trace(out, f + " cut " + part + "/3", String.join("\n", java.util.Arrays.copyOf(lines, n)) + "\n");
            }
        }
        System.out.print(out);
    }

    private static void trace(StringBuilder out, String label, String text) {
        out.append("== ").append(label).append('\n');
        out.append("load ").append(WebMain.load(text)).append('\n');
        WebMain.reset();
        out.append(WebMain.state()).append('\n');
        for (int i = 0; i < 300; i++) {
            int ran = WebMain.step(1);
            if (ran == 0) break;
            out.append(WebMain.state()).append('\n');
        }
        WebMain.reset();
        StringBuilder lists = new StringBuilder("lists");
        for (int i = 0; i < 300; i++) {
            int ran = WebMain.stepList();
            if (ran == 0) break;
            lists.append(' ').append(ran);
        }
        out.append(lists).append('\n');
        int undone = 0;
        while (WebMain.undo()) undone++;
        out.append("undone ").append(undone).append(' ').append(WebMain.state()).append('\n');
    }
}
