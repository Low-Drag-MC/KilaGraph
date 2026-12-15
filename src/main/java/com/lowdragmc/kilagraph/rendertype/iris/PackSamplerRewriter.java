package com.lowdragmc.kilagraph.rendertype.iris;

import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /**
     * @param source the rewritten source
     * @param sites  call sites rewritten per role; every role that was asked for is present, possibly with 0
     */
    public record Redirect(String source, Map<Role, Integer> sites) {
        public int sites(Role role) {
            return sites.getOrDefault(role, 0);
        }

        public int total() {
            return sites.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    // texture, texture2D, textureLod, texture2DLod, textureGrad, texture2DGrad, textureGradARB, texture2DGradARB.
    // The lookbehind keeps foo_texture( and member calls out.
    private static final String SAMPLE_CALL = "(?<![\\w.])texture(?:2D)?(?:Lod|Grad(?:ARB)?)?\\s*\\(\\s*";
    // what precedes a sampler's name in its declaration, and in a call it is the first argument of
    private static final Pattern DECLARED = Pattern.compile("\\bsampler\\w*\\s+$");
    private static final Pattern CALLED = Pattern.compile("(\\w+)\\s*\\(\\s*$");

    private PackSamplerRewriter() {}

    /**
     * Rewrites each read of a role's samplers into a call of that role's function:
     * {@code texture(gtexture, uv)} becomes {@code fn(uv)}, {@code textureLod(normals, uv, 0.0)} becomes
     * {@code fn(uv, 0.0)}. The arguments after the sampler are kept, so each function needs the
     * {@link #argumentOverloads} forms. Reads inside comments are left alone.
     *
     * <p>Not recognised, so the pack's texture is still read: {@code texelFetch}, the {@code *Offset} forms,
     * {@code textureProj}, {@code textureGather}, and a sampler passed to a function. Check the variant for still
     * active sampler uniforms to find those.</p>
     */
    public static Redirect redirect(String source, Map<Role, String> functions) {
        Map<Role, Integer> sites = new EnumMap<>(Role.class);
        Map<String, Role> bySampler = new LinkedHashMap<>();
        for (Map.Entry<Role, String> entry : functions.entrySet()) {
            sites.put(entry.getKey(), 0);
            for (String sampler : entry.getKey().samplers()) bySampler.put(sampler, entry.getKey());
        }
        if (bySampler.isEmpty()) return new Redirect(source, Collections.unmodifiableMap(sites));

        Pattern reads = Pattern.compile(SAMPLE_CALL + "(" + String.join("|", bySampler.keySet()) + ")\\s*,\\s*");
        Matcher m = reads.matcher(source);
        BitSet comments = null;
        StringBuilder out = null;
        int copied = 0;
        while (m.find()) {
            if (comments == null) comments = comments(source);
            if (comments.get(m.start())) continue;
            if (out == null) out = new StringBuilder(source.length() + 64);
            Role role = bySampler.get(m.group(1));
            out.append(source, copied, m.start()).append(functions.get(role)).append('(');
            copied = m.end();
            sites.merge(role, 1, Integer::sum);
        }
        if (out == null) return new Redirect(source, Collections.unmodifiableMap(sites));
        out.append(source, copied, source.length());
        return new Redirect(out.toString(), Collections.unmodifiableMap(sites));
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
        while (m.find()) {
            if (comments == null) comments = comments(source);
            if (comments.get(m.start())) continue;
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

    /** Header-side forward declarations of a redirect target in all the forms a rewritten read may call. */
    public static String forwardDeclarations(String function) {
        return "vec4 " + function + "(vec2 kgv_uv);\n"
                + "vec4 " + function + "(vec2 kgv_uv, float kgv_lodOrBias);\n"
                + "vec4 " + function + "(vec2 kgv_uv, vec2 kgv_dx, vec2 kgv_dy);\n";
    }

    /**
     * The LOD / bias and gradient forms of a redirect target, delegating to {@code function(vec2)}, which the caller
     * defines. The extra arguments are dropped: the replacement is evaluated per fragment, not filtered.
     */
    public static String argumentOverloads(String function) {
        return "vec4 " + function + "(vec2 kgv_uv, float kgv_lodOrBias) { return " + function + "(kgv_uv); }\n"
                + "vec4 " + function + "(vec2 kgv_uv, vec2 kgv_dx, vec2 kgv_dy) { return " + function + "(kgv_uv); }\n";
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

    private static BitSet comments(String source) {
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
