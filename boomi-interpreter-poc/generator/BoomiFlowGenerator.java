import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a Boomi process XML export and generates a standalone Java class
 * that performs the described flow: Start -> Property -> Notify -> Stop.
 *
 * The XML is only used at generation time. The generated Java file has no
 * dependency on the XML and can be compiled and run on its own.
 *
 * Usage: java BoomiFlowGenerator.java <input.xml> [output-directory]
 */
public class BoomiFlowGenerator {

    /** All shapes of the process indexed by their technical name (e.g. "shape4"). */
    private final Map<String, Element> shapesByName = new HashMap<>();

    /** Names of process properties (Java variables) already declared in generated code. */
    private final Set<String> declaredVariables = new LinkedHashSet<>();

    /** Accumulated body of the generated main() method. */
    private final StringBuilder body = new StringBuilder();

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: java BoomiFlowGenerator.java <input.xml> [output-directory]");
            System.exit(1);
        }
        Path xmlFile = Paths.get(args[0]);
        Path outDir = args.length > 1 ? Paths.get(args[1]) : Paths.get(".");
        new BoomiFlowGenerator().run(xmlFile, outDir);
    }

    private void run(Path xmlFile, Path outDir) throws Exception {
        // 1) Parse the XML document.
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        // Harden the parser against XXE.
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document doc = factory.newDocumentBuilder().parse(xmlFile.toFile());

        String processName = doc.getDocumentElement().getAttribute("name");
        String className = toJavaIdentifier(processName.isEmpty() ? "GeneratedProcess" : processName);

        // 2) Index all shapes by name and find the Start shape.
        NodeList shapes = doc.getElementsByTagName("shape");
        Element start = null;
        for (int i = 0; i < shapes.getLength(); i++) {
            Element shape = (Element) shapes.item(i);
            shapesByName.put(shape.getAttribute("name"), shape);
            if ("start".equals(shape.getAttribute("shapetype"))) {
                start = shape;
            }
        }
        if (start == null) {
            throw new IllegalStateException("The process contains no Start shape.");
        }

        // 3) Walk the flow from Start along the dragpoints (connectors) and emit code per shape.
        Set<String> visited = new LinkedHashSet<>();
        Element current = start;
        while (current != null) {
            String name = current.getAttribute("name");
            if (!visited.add(name)) {
                throw new IllegalStateException("Loop detected at shape " + name + " - not supported.");
            }
            emitShape(current);
            current = nextShape(current);
        }

        // 4) Write the generated, standalone Java source.
        String source = buildClass(className, processName, xmlFile.getFileName().toString());
        Files.createDirectories(outDir);
        Path target = outDir.resolve(className + ".java");
        Files.write(target, source.getBytes(StandardCharsets.UTF_8));
        System.out.println("Generated: " + target.toAbsolutePath());
    }

    /** Returns the shape the given shape is connected to, or null at the end of the flow. */
    private Element nextShape(Element shape) {
        NodeList dragpoints = shape.getElementsByTagName("dragpoint");
        if (dragpoints.getLength() == 0) {
            return null;
        }
        if (dragpoints.getLength() > 1) {
            throw new IllegalStateException("Branching is not supported (shape " + shape.getAttribute("name") + ").");
        }
        String target = ((Element) dragpoints.item(0)).getAttribute("toShape");
        Element next = shapesByName.get(target);
        if (next == null) {
            throw new IllegalStateException("Unknown target shape: " + target);
        }
        return next;
    }

    /** Dispatches code generation based on the shape type. */
    private void emitShape(Element shape) {
        String type = shape.getAttribute("shapetype");
        String label = shape.getAttribute("userlabel");
        body.append("        // --- Shape: ").append(label).append(" (").append(type).append(") ---\n");
        switch (type) {
            case "start":
                body.append("        // Remember the start time so the total execution time can be reported at the end.\n");
                body.append("        long startNanos = System.nanoTime();\n\n");
                break;
            case "documentproperties":
                emitProperties(shape);
                break;
            case "notify":
                emitNotify(shape);
                break;
            case "stop":
                body.append("        // Report how long the execution took (seconds, milliseconds and nanoseconds).\n");
                body.append("        long elapsedNanos = System.nanoTime() - startNanos;\n");
                body.append("        long seconds = elapsedNanos / 1_000_000_000L;\n");
                body.append("        long millis = (elapsedNanos / 1_000_000L) % 1000;\n");
                body.append("        long nanos = elapsedNanos % 1_000_000L;\n");
                body.append("        // Visual separator between the process output and the execution time.\n");
                body.append("        System.out.println(\"----------------------------------------\");\n");
                body.append("        // Locale.GERMANY gives a dot as the thousands separator (e.g. 5.000).\n");
                body.append("        System.out.println(String.format(java.util.Locale.GERMANY,\n");
                body.append("                \"Execution time: %,d s %,d ms %,d ns (total %,d ns)\",\n");
                body.append("                seconds, millis, nanos, elapsedNanos));\n");
                body.append("        // Process end.\n");
                body.append("        return;\n");
                break;
            default:
                throw new UnsupportedOperationException("Shape type not supported: " + type);
        }
    }

    /** Property shape: declares a Java variable for every property and assigns its static value. */
    private void emitProperties(Element shape) {
        NodeList props = shape.getElementsByTagName("documentproperty");
        for (int i = 0; i < props.getLength(); i++) {
            Element prop = (Element) props.item(i);
            // "process.DPP_Test" -> "DPP_Test"
            String propertyId = prop.getAttribute("propertyId");
            String varName = toJavaIdentifier(propertyId.substring(propertyId.lastIndexOf('.') + 1));

            NodeList values = prop.getElementsByTagName("parametervalue");
            if (values.getLength() != 1) {
                throw new UnsupportedOperationException("Only one value per property is supported: " + varName);
            }
            Element value = (Element) values.item(0);
            if (!"static".equals(value.getAttribute("valueType"))) {
                throw new UnsupportedOperationException("Only static values are supported: " + varName);
            }
            Element staticParam = (Element) value.getElementsByTagName("staticparameter").item(0);
            String staticValue = staticParam.getAttribute("staticproperty");

            body.append("        String ").append(varName).append(" = \"")
                .append(escape(staticValue)).append("\";\n");
            declaredVariables.add(varName);
        }
        body.append("\n");
    }

    /** Notify shape: prints the message to the console with {n} placeholders replaced by variables. */
    private void emitNotify(Element shape) {
        String template = textOf(shape, "notifyMessage");
        String level = textOf(shape, "notifyMessageLevel");

        // Map placeholder {key+1} -> Java variable name (Boomi numbers placeholders from 1).
        Map<Integer, String> params = new HashMap<>();
        NodeList values = ((Element) shape.getElementsByTagName("notifyParameters").item(0))
            .getElementsByTagName("parametervalue");
        for (int i = 0; i < values.getLength(); i++) {
            Element value = (Element) values.item(i);
            int key = Integer.parseInt(value.getAttribute("key"));
            if (!"process".equals(value.getAttribute("valueType"))) {
                throw new UnsupportedOperationException("Only process property parameters are supported.");
            }
            Element param = (Element) value.getElementsByTagName("processparameter").item(0);
            String var = toJavaIdentifier(param.getAttribute("processproperty"));
            if (!declaredVariables.contains(var)) {
                throw new IllegalStateException("Notify uses undeclared property: " + var);
            }
            params.put(key + 1, var);
        }

        // Build a Java string concatenation expression from the template.
        StringBuilder expr = new StringBuilder();
        Matcher m = Pattern.compile("\\{(\\d+)\\}").matcher(template);
        int last = 0;
        while (m.find()) {
            String var = params.get(Integer.parseInt(m.group(1)));
            if (var == null) {
                throw new IllegalStateException("No parameter for placeholder " + m.group());
            }
            expr.append("\"").append(escape(template.substring(last, m.start()))).append("\" + ")
                .append(var).append(" + ");
            last = m.end();
        }
        expr.append("\"").append(escape(template.substring(last))).append("\"");

        body.append("        String message = ").append(expr).append(";\n");
        body.append("        System.out.println(\"[").append(escape(level)).append("] \" + message);\n\n");
    }

    /** Assembles the complete source of the generated class. */
    private String buildClass(String className, String processName, String xmlName) {
        StringBuilder sb = new StringBuilder();
        sb.append("/**\n");
        sb.append(" * Process \"").append(processName).append("\".\n");
        sb.append(" * Generated from ").append(xmlName).append(" by BoomiFlowGenerator.\n");
        sb.append(" * This class is standalone and does not need the XML at runtime.\n");
        sb.append(" *\n");
        sb.append(" * Flow: Start -> Property -> Notify -> End\n");
        sb.append(" */\n");
        sb.append("public class ").append(className).append(" {\n\n");
        sb.append("    public static void main(String[] args) {\n");
        sb.append(body);
        sb.append("    }\n");
        sb.append("}\n");
        return sb.toString();
    }

    /** Returns the text content of the first descendant element with the given tag name. */
    private static String textOf(Element parent, String tag) {
        Node n = parent.getElementsByTagName(tag).item(0);
        if (n == null) {
            throw new IllegalStateException("Missing element: " + tag);
        }
        return n.getTextContent();
    }

    /** Escapes text so it can be placed inside a Java string literal. */
    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Converts arbitrary text into a valid Java identifier. */
    private static String toJavaIdentifier(String s) {
        String id = s.replaceAll("[^A-Za-z0-9_]", "_");
        if (id.isEmpty() || Character.isDigit(id.charAt(0))) {
            id = "_" + id;
        }
        return id;
    }
}
