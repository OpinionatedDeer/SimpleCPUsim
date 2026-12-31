package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prints a trace of the exported web API on the JVM. web/parity.mjs prints the same trace from
 * the TeaVM build; `./gradlew :web:parity` diffs them. Keep the two drivers in step.
 *
 * Input: the config directory. For each machine in config/index.json without programs (and each cut to a
 * third and two thirds of its lines): the load result, info, the state before and after every micro-op (up
 * to 300), the stepList counts after a reset, then the state after undoing everything. For each program
 * (with its group's machine): load, info, the assemble result, the state after each of up to 150
 * stepInstruction calls, then after 40 undos.
 */
public class WebTrace {

    private static final Pattern ENTRY = Pattern.compile("\"(machine|program)\"\\s*:\\s*\"([^\"]+)\"");

    public static void main(String[] args) throws IOException {
        Path dir = Path.of(args[0]);
        String index = Files.readString(dir.resolve("index.json"));
        StringBuilder out = new StringBuilder();
        // A machine with programs is traced through them; one without, on its own (as in config/index.json)
        List<String[]> programs = new ArrayList<>();
        List<String> machines = new ArrayList<>();
        String machine = null;
        boolean hasPrograms = false;
        Matcher m = ENTRY.matcher(index);
        while (m.find()) {
            if (m.group(1).equals("machine")) {
                if (machine != null && !hasPrograms) machines.add(machine);
                machine = m.group(2);
                hasPrograms = false;
            } else {
                programs.add(new String[]{machine, m.group(2)});
                hasPrograms = true;
            }
        }
        if (machine != null && !hasPrograms) machines.add(machine);
        for (String f : machines) {
            String text = Files.readString(dir.resolve(f));
            String[] lines = text.split("\n", -1);
            trace(out, f, text);
            for (int part = 1; part <= 2; part++) {
                int n = lines.length * part / 3;
                trace(out, f + " cut " + part + "/3", String.join("\n", java.util.Arrays.copyOf(lines, n)) + "\n");
            }
        }
        for (String[] p : programs) {
            out.append("== ").append(p[1]).append('\n');
            out.append("load ").append(WebMain.load(Files.readString(dir.resolve(p[0])))).append('\n');
            out.append(WebMain.info()).append('\n');
            out.append("assemble ").append(WebMain.assemble(Files.readString(dir.resolve(p[1])))).append('\n');
            out.append(WebMain.state()).append('\n');
            for (int i = 0; i < 150; i++) {
                int ran = WebMain.stepInstruction();
                if (ran == 0) break;
                out.append(ran).append(' ').append(WebMain.state()).append('\n');
            }
            for (int i = 0; i < 40 && WebMain.undo(); i++) { }
            out.append("undo ").append(WebMain.state()).append('\n');
        }
        System.out.print(out);
    }

    private static void trace(StringBuilder out, String label, String text) {
        out.append("== ").append(label).append('\n');
        out.append("load ").append(WebMain.load(text)).append('\n');
        out.append(WebMain.info()).append('\n');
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
