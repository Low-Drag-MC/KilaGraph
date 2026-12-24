package com.lowdragmc.kilagraph.rendertype.iris;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * String rewrites over a pack program's GLSL as Iris has patched it: redirect the pack's albedo / normal-map /
 * specular-map reads to functions we inject, and place our declarations and definitions. Pure string logic, no Iris
 * or GL types.
 */
public final class PackSamplerRewriter {

    /** The pack textures a variant replaces, and the sampler names packs read them through. */
    public enum Role {
        /** Iris renames the {@code texture} and {@code gcolor} samplers to {@code gtexture}, but not {@code tex}
         *  (Complementary). {@code gcolor} stays for sources that skipped the rename. */
        ALBEDO("gtexture", "tex", "gcolor"),
        /** LabPBR {@code _n}. */
        NORMALS("normals"),
        /** LabPBR {@code _s}. */
        SPECULAR("specular");

        private final List<String> samplers;

        Role(String... samplers) {
            this.samplers = List.of(samplers);
        }

        public List<String> samplers() {
            return samplers;
        }
    }

    /** @param sites call sites rewritten per role; every role that was asked for is present, possibly with 0 */
    public record Redirect(String source, Map<Role, Integer> sites) {
        public int sites(Role role) {
            return sites.getOrDefault(role, 0);
        }

        public int total() {
            return sites.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    /** Appended to a role's function for the {@code textureGather} reads, which return one component of 4 texels. */
    public static final String GATHER_SUFFIX = "Gather";

    // Every GLSL 330 read of a sampler2D but the gathers: texture / textureLod / textureGrad (and the texture2D and
    // *ARB spellings a source Iris did not normalise may still use), the *Offset forms, textureProj*, texelFetch*.
    // The lookbehind keeps foo_texture( and member calls out.
    private static final String SAMPLE_FUNCTIONS = "texture(?:2D)?(?:Lod|Grad(?:ARB)?)?|textureLodOffset"
            + "|textureGradOffset|textureOffset|textureProj(?:Lod|Grad)?(?:Offset)?|texelFetch(?:Offset)?";
    private static final String GATHER_FUNCTIONS = "textureGather(?:Offset)?";
    // what precedes a sampler's name in its declaration, and in a call it is the first argument of
    private static final Pattern DECLARED = Pattern.compile("\\bsampler\\w*\\s+$");
    private static final Pattern CALLED = Pattern.compile("(\\w+)\\s*\\(\\s*$");

    private PackSamplerRewriter() {}

    /**
     * Rewrites each read of a role's samplers into a call of that role's function:
     * {@code texture(gtexture, uv)} becomes {@code fn(uv)}, {@code textureLod(normals, uv, 0.0)} becomes
     * {@code fn(uv, 0.0)}, {@code texelFetch(tex, c, 0)} becomes {@code fn(c, 0)}, and a gather
     * {@code fnGather(...)}. The arguments after the sampler are kept, so each function needs every
     * {@link #forwardDeclarations} form. Reads inside comments are left alone.
     *
     * <p>Not recognised, so the pack's texture is still read: a sampler passed to one of the pack's own functions
     * ({@link #forwardSamplerArguments} turns those into reads first). Check the variant for still active sampler
     * uniforms, or {@link #residualReads}, to find what is left.</p>
     */
    public static Redirect redirect(String source, Map<Role, String> functions) {
        Map<Role, Integer> sites = new EnumMap<>(Role.class);
        Map<String, Role> bySampler = new LinkedHashMap<>();
        for (Map.Entry<Role, String> entry : functions.entrySet()) {
            sites.put(entry.getKey(), 0);
            for (String sampler : entry.getKey().samplers()) bySampler.put(sampler, entry.getKey());
        }
        if (bySampler.isEmpty()) return new Redirect(source, Collections.unmodifiableMap(sites));

        Pattern reads = Pattern.compile("(?<![\\w.])(" + SAMPLE_FUNCTIONS + "|" + GATHER_FUNCTIONS + ")\\s*\\(\\s*("
                + String.join("|", bySampler.keySet()) + ")\\s*,\\s*");
        Matcher m = reads.matcher(source);
        BitSet comments = null;
        Shadows shadows = null;
        StringBuilder out = null;
        int copied = 0;
        while (m.find()) {
            if (comments == null) {
                comments = comments(source);
                shadows = Shadows.of(source, comments, bySampler.keySet());
            }
            if (comments.get(m.start()) || shadows.covers(m.group(2), m.start(2))) continue;
            if (out == null) out = new StringBuilder(source.length() + 64);
            Role role = bySampler.get(m.group(2));
            String function = functions.get(role) + (m.group(1).startsWith("textureGather") ? GATHER_SUFFIX : "");
            out.append(source, copied, m.start()).append(function).append('(');
            copied = m.end();
            sites.merge(role, 1, Integer::sum);
        }
        if (out == null) return new Redirect(source, Collections.unmodifiableMap(sites));
        out.append(source, copied, source.length());
        return new Redirect(out.toString(), Collections.unmodifiableMap(sites));
    }

    /** @param clones the functions copied, as {@code "clone <- original"} */
    public record Forwarded(String source, List<String> clones) {}

    // how many levels of a sampler handed on from one function to the next are followed
    private static final int MAX_FORWARD_DEPTH = 8;
    private static final Set<String> NOT_FUNCTIONS = Set.of("if", "for", "while", "switch", "return", "else", "do");
    // a definition or prototype at file scope: return type (with qualifiers), name, parameters, then '{' or ';'
    private static final Pattern FUNCTION = Pattern.compile("(?m)^[ \\t]*"
            + "((?:[A-Za-z_]\\w*[ \\t]+)*[A-Za-z_]\\w*(?:[ \\t]*\\[[^\\]]*])*[ \\t]+)([A-Za-z_]\\w*)\\s*"
            + "\\(((?:[^()]++|\\([^()]*+\\))*+)\\)\\s*([{;])");

    /** A function definition or prototype; {@code end} is its closing '}', or just past its ';'. */
    private record Function(String name, String returnType, List<String> parameters, int nameStart, int end,
                            boolean definition) {
        @Nullable
        String parameterName(int index) {
            String[] tokens = parameters.get(index).replaceAll("\\[[^]]*]", "").trim().split("\\s+");
            return tokens.length < 2 ? null : tokens[tokens.length - 1];
        }

        boolean isSampler(int index) {
            return List.of(parameters.get(index).trim().split("\\s+")).contains("sampler2D");
        }
    }

    /** A call passing a role's sampler as the function's {@code index}th argument. */
    private record Call(int nameStart, int close, List<String> arguments, Function function, int index,
                        String sampler) {
        String key() {
            return function.name() + "/" + index + "/" + sampler;
        }
    }

    private record Edit(int start, int end, String text) {}

    /**
     * Makes the reads {@link #redirect} cannot see, through a sampler the pack hands to a function of its own
     * ({@code float f(sampler2D s, vec2 uv) { return texture(s, uv).a; } ... f(gtexture, uv)}), into reads it can see:
     * each such function gets a copy without that parameter, reading the role's sampler by name, placed right after it
     * (and after its prototype, if it has one), and the calls passing a role's sampler call the copy. Followed through
     * functions that hand the sampler on. Functions whose name is overloaded are left alone.
     */
    public static Forwarded forwardSamplerArguments(String source, Collection<Role> roles) {
        Set<String> samplers = new LinkedHashSet<>();
        roles.forEach(role -> samplers.addAll(role.samplers()));
        List<String> clones = new ArrayList<>();
        if (samplers.isEmpty()) return new Forwarded(source, List.of());
        for (int level = 0; level < MAX_FORWARD_DEPTH; level++) {
            String next = forwardOnce(source, samplers, clones);
            if (next == null) break;
            source = next;
        }
        return new Forwarded(source, List.copyOf(clones));
    }

    /** One level of {@link #forwardSamplerArguments}; null when there is nothing (more) to forward. */
    @Nullable
    private static String forwardOnce(String source, Set<String> samplers, List<String> clones) {
        BitSet comments = comments(source);
        Map<String, List<Function>> byName = functions(source, comments);
        Shadows shadows = Shadows.of(source, comments, samplers);

        List<Call> calls = new ArrayList<>();
        for (List<Function> declared : byName.values()) {
            List<Function> definitions = declared.stream().filter(Function::definition).toList();
            if (definitions.size() != 1) continue;
            Function function = definitions.get(0);
            if (IntStream.range(0, function.parameters().size()).noneMatch(function::isSampler)) continue;
            Set<Integer> declarationNames = new HashSet<>();
            declared.forEach(f -> declarationNames.add(f.nameStart()));
            Matcher call = Pattern.compile("(?<![\\w.])" + Pattern.quote(function.name()) + "\\s*\\(").matcher(source);
            while (call.find()) {
                if (declarationNames.contains(call.start()) || comments.get(call.start())) continue;
                int close = matchingParen(source, call.end() - 1, comments);
                if (close < 0) continue;
                List<String> arguments = splitTopLevel(source.substring(call.end(), close));
                if (arguments.size() != function.parameters().size()) continue;
                for (int i = 0; i < arguments.size(); i++) {
                    String argument = arguments.get(i).trim();
                    // an argument and its call are in the same scope
                    if (function.isSampler(i) && samplers.contains(argument)
                            && !shadows.covers(argument, call.start())) {
                        calls.add(new Call(call.start(), close, arguments, function, i, argument));
                        break;
                    }
                }
            }
        }
        // A call inside another's arguments is left for the next level: rewriting both at once would lose one.
        calls.removeIf(outer -> calls.stream().anyMatch(inner -> inner != outer
                && inner.nameStart() > outer.nameStart() && inner.nameStart() < outer.close()));
        if (calls.isEmpty()) return null;

        List<Edit> edits = new ArrayList<>();
        Map<String, String> cloneNames = new LinkedHashMap<>();
        for (Call call : calls) {
            String clone = cloneNames.get(call.key());
            if (clone == null) {
                clone = cloneName(call);
                // a copy an earlier level made, for a call that was then inside another call's arguments
                if (!byName.containsKey(clone)) {
                    cloneFunction(source, call, clone, byName.get(call.function().name()), edits);
                    clones.add(clone + " <- " + call.function().name());
                }
                cloneNames.put(call.key(), clone);
            }
            List<String> arguments = new ArrayList<>(call.arguments());
            arguments.remove(call.index());
            StringBuilder text = new StringBuilder(clone).append('(');
            for (int i = 0; i < arguments.size(); i++) {
                if (i > 0) text.append(',');
                text.append(i == 0 ? arguments.get(i).stripLeading() : arguments.get(i));
            }
            edits.add(new Edit(call.nameStart(), call.close(), text.toString()));
        }
        // back to front, so each edit's offsets are still those of the source it was found in
        edits.sort((a, b) -> Integer.compare(b.start(), a.start()));
        StringBuilder out = new StringBuilder(source);
        for (Edit edit : edits) out.replace(edit.start(), edit.end(), edit.text());
        return out.toString();
    }

    private static String cloneName(Call call) {
        // GLSL reserves names with "__"
        return ("kgc_" + call.sampler() + "_" + call.index() + "_" + call.function().name()).replaceAll("_+", "_");
    }

    /**
     * Adds the edits that place {@code clone}, a copy of {@code call}'s function without the sampler parameter,
     * reading {@code call.sampler()} instead, after the function and after each of its prototypes.
     */
    private static void cloneFunction(String source, Call call, String clone, List<Function> declared,
                                      List<Edit> edits) {
        Function function = call.function();
        List<String> kept = new ArrayList<>();
        for (int i = 0; i < function.parameters().size(); i++) {
            if (i != call.index()) kept.add(function.parameters().get(i).trim());
        }
        String signature = function.returnType() + " " + clone + "(" + String.join(", ", kept) + ")";
        String body = source.substring(source.indexOf('{', function.nameStart()), function.end() + 1);
        String parameter = function.parameterName(call.index());
        if (parameter != null) {
            body = body.replaceAll("(?<![\\w.])" + Pattern.quote(parameter) + "(?!\\w)", call.sampler());
        }
        edits.add(new Edit(function.end() + 1, function.end() + 1, "\n" + signature + " " + body));
        for (Function prototype : declared) {
            if (!prototype.definition()) {
                edits.add(new Edit(prototype.end(), prototype.end(), "\n" + signature + ";"));
            }
        }
    }

    static Set<String> definedFunctions(String source) {
        Set<String> names = new LinkedHashSet<>();
        functions(source, comments(source)).forEach((name, declared) -> {
            if (declared.stream().anyMatch(Function::definition)) names.add(name);
        });
        return names;
    }

    /** The functions defined or declared at file scope, by name. */
    private static Map<String, List<Function>> functions(String source, BitSet comments) {
        int[] depth = braceDepth(source, comments);
        Map<String, List<Function>> byName = new LinkedHashMap<>();
        Matcher m = FUNCTION.matcher(source);
        while (m.find()) {
            if (comments.get(m.start(2)) || depth[m.start(2)] != 0) continue;
            String name = m.group(2);
            String type = m.group(1).trim();
            if (NOT_FUNCTIONS.contains(name) || NOT_FUNCTIONS.contains(type)) continue;
            boolean definition = m.group(4).equals("{");
            int end = definition ? matchingBrace(source, m.end(4) - 1, comments) : m.end();
            if (end < 0) continue;
            List<String> parameters = splitTopLevel(m.group(3));
            if (parameters.size() == 1 && (parameters.get(0).isBlank() || parameters.get(0).trim().equals("void"))) {
                parameters = List.of();
            }
            byName.computeIfAbsent(name, k -> new ArrayList<>())
                    .add(new Function(name, type, parameters, m.start(2), end, definition));
        }
        return byName;
    }

    // what may come before an identifier in a statement without declaring it
    private static final Set<String> NOT_TYPES = Set.of("return", "else", "case", "do");

    /**
     * Where a sampler's name means a parameter or local variable of that name rather than the pack's uniform: the
     * body of a function with such a parameter ({@code vec4 bicubic(sampler2D tex, vec2 uv)}, called with any texture),
     * and the rest of the block after a local declared with it ({@code float specular = ...}).
     */
    private static final class Shadows {
        private final Map<String, List<int[]>> ranges = new HashMap<>();

        static Shadows of(String source, BitSet comments, Collection<String> names) {
            Shadows shadows = new Shadows();
            for (List<Function> declared : functions(source, comments).values()) {
                for (Function function : declared) {
                    if (!function.definition()) continue;
                    for (int i = 0; i < function.parameters().size(); i++) {
                        String parameter = function.parameterName(i);
                        if (parameter != null && names.contains(parameter)) {
                            shadows.add(parameter, source.indexOf('{', function.nameStart()), function.end() + 1);
                        }
                    }
                }
            }
            int[] depth = braceDepth(source, comments);
            Matcher local = Pattern.compile("(?<![\\w.])([A-Za-z_]\\w*)\\s+(" + String.join("|", names) + ")(?!\\w)")
                    .matcher(source);
            int from = 0;
            while (local.find(from)) {
                from = local.start(2);
                int at = local.start(2);
                if (depth[at] == 0 || comments.get(at) || NOT_TYPES.contains(local.group(1))) continue;
                // a local's scope starts after its initializer: in vec4 tex = texture(tex, uv); the read is the uniform
                int start = source.indexOf(';', at);
                if (start < 0) continue;
                int end = start;
                while (end < source.length() && depth[end + 1] >= depth[at]) end++;
                shadows.add(local.group(2), at, local.end(2));
                shadows.add(local.group(2), start, end + 1);
            }
            return shadows;
        }

        private void add(String name, int start, int end) {
            ranges.computeIfAbsent(name, k -> new ArrayList<>()).add(new int[]{start, end});
        }

        boolean covers(String name, int at) {
            List<int[]> list = ranges.get(name);
            if (list == null) return false;
            for (int[] range : list) {
                if (at >= range[0] && at < range[1]) return true;
            }
            return false;
        }
    }

    /**
     * Whether {@code source} calls one of {@code functions} outside every function: to initialize a global, which
     * happens before {@code main()} runs.
     */
    static boolean callsAtFileScope(String source, Collection<String> functions) {
        Matcher m = Pattern.compile("(?<![\\w.])(?:" + String.join("|", functions) + ")\\s*\\(").matcher(source);
        BitSet comments = null;
        int[] depth = null;
        while (m.find()) {
            if (comments == null) {
                comments = comments(source);
                depth = braceDepth(source, comments);
            }
            if (!comments.get(m.start()) && depth[m.start()] == 0) return true;
        }
        return false;
    }

    /** Brace depth before each character, outside comments. */
    private static int[] braceDepth(String source, BitSet comments) {
        int[] depth = new int[source.length() + 1];
        int d = 0;
        for (int i = 0; i < source.length(); i++) {
            depth[i] = d;
            if (comments.get(i)) continue;
            char c = source.charAt(i);
            if (c == '{') d++;
            else if (c == '}') d = Math.max(0, d - 1);
        }
        depth[source.length()] = d;
        return depth;
    }

    private static int matchingBrace(String source, int open, BitSet comments) {
        return matching(source, open, '{', '}', comments);
    }

    private static int matchingParen(String source, int open, BitSet comments) {
        return matching(source, open, '(', ')', comments);
    }

    /** The index of what closes the {@code opening} at {@code open}, or -1. */
    private static int matching(String source, int open, char opening, char closing, BitSet comments) {
        int d = 0;
        for (int i = open; i < source.length(); i++) {
            if (comments.get(i)) continue;
            char c = source.charAt(i);
            if (c == opening) d++;
            else if (c == closing && --d == 0) return i;
        }
        return -1;
    }

    /** Splits a parameter or argument list at its top-level commas, keeping each piece's own spacing. */
    private static List<String> splitTopLevel(String list) {
        List<String> out = new ArrayList<>();
        int d = 0;
        int from = 0;
        for (int i = 0; i < list.length(); i++) {
            char c = list.charAt(i);
            if (c == '(' || c == '[') d++;
            else if (c == ')' || c == ']') d--;
            else if (c == ',' && d == 0) {
                out.add(list.substring(from, i));
                from = i + 1;
            }
        }
        out.add(list.substring(from));
        return out;
    }

    /**
     * Uses of the roles' samplers left in {@code source}, keyed {@code "function(sampler)"} by the call they are an
     * argument of, {@code "?(sampler)"} when not directly inside one. What {@link #redirect} does not recognise shows
     * here; size queries ({@code textureSize}) and declarations are not reads and are left out, so a sampler can stay
     * an active uniform with nothing counted.
     */
    public static Map<String, Integer> residualReads(String source, Collection<Role> roles) {
        Map<String, Integer> out = new TreeMap<>();
        List<String> names = roles.stream().flatMap(role -> role.samplers().stream()).toList();
        if (names.isEmpty()) return out;
        Matcher m = Pattern.compile("(?<![\\w.])(" + String.join("|", names) + ")(?!\\w)").matcher(source);
        BitSet comments = null;
        Shadows shadows = null;
        while (m.find()) {
            if (comments == null) {
                comments = comments(source);
                shadows = Shadows.of(source, comments, names);
            }
            if (comments.get(m.start()) || shadows.covers(m.group(1), m.start())) continue;
            String before = source.substring(Math.max(0, m.start() - 64), m.start());
            if (DECLARED.matcher(before).find()) continue;
            Matcher call = CALLED.matcher(before);
            String function = call.find() ? call.group(1) : "?";
            if (function.equals("textureSize")) continue;
            out.merge(function + "(" + m.group(1) + ")", 1, Integer::sum);
        }
        return out;
    }

    /**
     * Places {@code declarations} after the leading {@code #version} / {@code #extension} / other directives and
     * comments, and appends {@code definitions} at the end, where everything the pack declares is in scope.
     */
    public static String inject(String source, String declarations, String definitions) {
        String withDeclarations = insertAfterHeader(source, declarations);
        if (definitions.isEmpty()) return withDeclarations;
        return withDeclarations + (withDeclarations.endsWith("\n") ? "" : "\n") + definitions;
    }

    /**
     * Inserts {@code text} before the first code of {@code source}: past blank lines, preprocessor directives and
     * comments. {@code #extension} must come before any non-preprocessor token, so nothing may be inserted above
     * a directive.
     */
    public static String insertAfterHeader(String source, String text) {
        if (!text.endsWith("\n")) text = text + "\n";
        int at = headerEnd(source);
        if (at == source.length() && !source.isEmpty() && !source.endsWith("\n")) return source + "\n" + text;
        return source.substring(0, at) + text + source.substring(at);
    }

    /**
     * A form a rewritten read calls its function in: the parameters after the dropped sampler, and the coordinate it
     * hands the base {@code (vec2)} form. No two forms can match one call, even through GLSL's implicit int-to-float
     * conversion, so overload resolution always picks the read's own.
     */
    private record Form(String parameters, String uv) {}

    private static final List<Form> FORMS = forms();
    private static final String BASE_PARAMETERS = "vec2 kgv_uv";

    private static List<Form> forms() {
        List<Form> forms = new java.util.ArrayList<>();
        // texture(bias) / textureLod, textureGrad, textureOffset(bias), textureLodOffset, textureGradOffset
        String[] tails = {"", ", float kgv_lodOrBias", ", vec2 kgv_dx, vec2 kgv_dy", ", ivec2 kgv_offset",
                ", ivec2 kgv_offset, float kgv_bias", ", float kgv_lod, ivec2 kgv_offset",
                ", vec2 kgv_dx, vec2 kgv_dy, ivec2 kgv_offset"};
        for (String tail : tails) {
            if (!tail.isEmpty()) forms.add(new Form(BASE_PARAMETERS + tail, "kgv_uv"));
        }
        // the same tails over textureProj's homogeneous coordinate
        for (String tail : tails) {
            forms.add(new Form("vec3 kgv_p" + tail, "kgv_p.xy / kgv_p.z"));
            forms.add(new Form("vec4 kgv_p" + tail, "kgv_p.xy / kgv_p.w"));
        }
        // texelFetch / texelFetchOffset name a texel, not a normalised coordinate
        forms.add(new Form("ivec2 kgv_texel, int kgv_lod", "vec2(0.0)"));
        forms.add(new Form("ivec2 kgv_texel, int kgv_lod, ivec2 kgv_offset", "vec2(0.0)"));
        return List.copyOf(forms);
    }

    /**
     * Header-side forward declarations of a redirect target in all the forms a rewritten read may call, and of its
     * {@link #GATHER_SUFFIX} function.
     */
    public static String forwardDeclarations(String function) {
        StringBuilder sb = new StringBuilder();
        sb.append("vec4 ").append(function).append('(').append(BASE_PARAMETERS).append(");\n");
        for (Form form : FORMS) {
            sb.append("vec4 ").append(function).append('(').append(form.parameters()).append(");\n");
        }
        String gather = function + GATHER_SUFFIX;
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv);\n");
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv, int kgv_comp);\n");
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv, ivec2 kgv_offset);\n");
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv, ivec2 kgv_offset, int kgv_comp);\n");
        return sb.toString();
    }

    /**
     * Every form of a redirect target but the base {@code function(vec2)}, which the caller defines, delegating to
     * it; and the gathers, which repeat one component of it. The extra arguments are dropped and a
     * {@code texelFetch} delegates with (0, 0): the replacement is one value per fragment, not a filtered texture.
     */
    public static String argumentOverloads(String function) {
        StringBuilder sb = new StringBuilder();
        for (Form form : FORMS) {
            sb.append("vec4 ").append(function).append('(').append(form.parameters()).append(") { return ")
                    .append(function).append('(').append(form.uv()).append("); }\n");
        }
        String gather = function + GATHER_SUFFIX;
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv) { return vec4(").append(function)
                .append("(kgv_uv).r); }\n");
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv, int kgv_comp) { return vec4(").append(function)
                .append("(kgv_uv)[kgv_comp]); }\n");
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv, ivec2 kgv_offset) { return ").append(gather)
                .append("(kgv_uv); }\n");
        sb.append("vec4 ").append(gather).append("(vec2 kgv_uv, ivec2 kgv_offset, int kgv_comp) { return ")
                .append(gather).append("(kgv_uv, kgv_comp); }\n");
        return sb.toString();
    }

    static int headerEnd(String source) {
        int n = source.length();
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (source.startsWith("//", i) || c == '#') {
                int eol = source.indexOf('\n', i);
                i = eol < 0 ? n : eol;
            } else if (source.startsWith("/*", i)) {
                int close = source.indexOf("*/", i + 2);
                i = close < 0 ? n : close + 2;
            } else {
                // Before the line's indentation when the code starts the line, else right at it (after a comment).
                int lineStart = source.lastIndexOf('\n', i - 1) + 1;
                return source.substring(lineStart, i).isBlank() ? lineStart : i;
            }
        }
        return n;
    }

    /** The characters of {@code source} inside a comment. */
    static BitSet comments(String source) {
        BitSet mask = new BitSet(source.length());
        int n = source.length();
        int i = 0;
        while (i < n - 1) {
            if (source.charAt(i) != '/') {
                i++;
                continue;
            }
            char next = source.charAt(i + 1);
            if (next == '/') {
                int eol = source.indexOf('\n', i);
                int end = eol < 0 ? n : eol;
                mask.set(i, end);
                i = end;
            } else if (next == '*') {
                int close = source.indexOf("*/", i + 2);
                int end = close < 0 ? n : close + 2;
                mask.set(i, end);
                i = end;
            } else {
                i++;
            }
        }
        return mask;
    }
}
