package com.lowdragmc.kilagraph.rendertype.compiler;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A graph compiled for a shader pack's program to call ({@link ShaderGraphCompiler#compileSurface()}): the pack's
 * program, not ours, places the vertex, lights the surface and fogs it.
 *
 * <p>The program the sources go into supplies what depends on it, before them:</p>
 * <ul>
 *   <li>the {@link #vertexIncludes} / {@link #fragmentIncludes} inlined (Minecraft's {@code #moj_import} files, which
 *       a pack's program does not process);</li>
 *   <li>the {@link #vertexBuiltins} / {@link #fragmentBuiltins} declared or defined to the pass's own values (the
 *       vanilla names, {@code ModelViewMat}, {@code FogColor}, ..., and KilaGraph's {@code kg_*});</li>
 *   <li>the {@link #varyings} declared in its GLSL version's spelling ({@link #varyingDeclarations}).</li>
 * </ul>
 * <p>Then, in the vertex {@code main()}, before anything reads its attributes: each {@link #vertexInputs} global set
 * from its own attribute, {@code kg_vertex();}, and its position / normal reads replaced by {@link #OUT_POSITION} /
 * {@link #OUT_NORMAL}. In the fragment {@code main()}, first: {@code kg_Surface kg_s = kg_surface();}, which discards
 * below the graph's cutoff (a host whose program takes derivatives after it puts that off till its end), and its
 * texture reads answered from {@code kg_s}.</p>
 *
 * @param vertexSource       structs, material uniforms, inputs and results, the host's prelude, helper functions and
 *                           {@code void kg_vertex()}
 * @param fragmentSource     structs, material uniforms, {@link #STRUCT}, the host's prelude, helper functions and
 *                           {@code kg_Surface kg_surface()}
 * @param hostSamplers       the samplers the host's prelude declares ({@link ShaderGraphCompiler#hostSamplers()})
 * @param vertexInputs       the {@code kg_in_*} globals the vertex source reads: name -> GLSL type
 * @param varyings           GLSL identifier ({@code kg_v_*}) -> type
 * @param unsupportedBlocks  blocks a pack's program cannot honour (the clip-space Position block): a host draws a graph
 *                           with any of these its own way
 * @param displacesPosition  whether a Position block moves the vertex ({@link #OUT_POSITION} differs from the input)
 * @param displacesNormal    whether a Normal block turns the vertex normal
 * @param emitsColor         whether a lit graph has an Emission block, so {@code emissionColor} is not always black
 * @param setsEmissiveness   whether a lit graph has an Emissiveness block, whose strength {@code emission} then is
 *                           whatever the emission colour
 */
public record CompiledSurface(
        String vertexSource,
        String fragmentSource,
        List<String> hostSamplers,
        List<String> vertexIncludes,
        List<String> fragmentIncludes,
        Map<String, GlslType> vertexBuiltins,
        Map<String, GlslType> fragmentBuiltins,
        Map<String, String> vertexInputs,
        Map<String, GlslType> varyings,
        MaterialUniformLayout layout,
        Map<String, float[]> uniformDefaults,
        Map<String, SamplerDefault> samplerDefaults,
        Map<String, MaterialUniformLayout.Field> uniformFields,
        Map<String, String> variableSamplers,
        RenderTypeGraph.Settings settings,
        List<StageError> stageErrors,
        List<UUID> unsupportedBlocks,
        List<String> missingAttributes,
        boolean usesOverlay,
        boolean usesLightmap,
        boolean usesSceneColor,
        boolean usesSceneDepth,
        boolean displacesPosition,
        boolean displacesNormal,
        boolean tangentBasisDegraded,
        boolean emitsColor,
        boolean setsEmissiveness) {

    /** Prefix of the vertex inputs: {@code kg_in_} + the vertex element's attribute name. */
    public static final String INPUT_PREFIX = "kg_in_";
    /** The position the host draws the vertex at, in the space of its position input. */
    public static final String OUT_POSITION = "kg_outPosition";
    /** The normal the host lights the vertex with, in the space of its normal input. */
    public static final String OUT_NORMAL = "kg_outNormal";
    public static final String VERTEX_FUNCTION = "kg_vertex";
    public static final String SURFACE_FUNCTION = "kg_surface";
    public static final String STRUCT_NAME = "kg_Surface";

    /**
     * What {@code kg_surface()} returns. {@code albedo} / {@code alpha} are the colour a pack takes as its texture's;
     * {@code normal} is in tangent space; the rest in 0..1, the defaults where the graph has no block. {@code emission}
     * is the glow strength, its colour the albedo's (all LabPBR carries); {@code emissionColor} the Emission block's own
     * colour, for a host that adds a glow of its own. An unlit graph's emission is already in its albedo.
     */
    public static final String STRUCT = """
            struct kg_Surface {
                vec3 albedo;
                float alpha;
                vec3 normal;
                float smoothness;
                float metallic;
                float ao;
                float height;
                float porosity;
                float sss;
                float emission;
                vec3 emissionColor;
            };""";

    /** Whether a host can draw this through a pack's program at all. */
    public boolean isDrawable() {
        return stageErrors.isEmpty() && unsupportedBlocks.isEmpty();
    }

    /**
     * The {@link #varyings} declared for one stage: {@code out} / {@code in} with {@code flat} where the type needs it,
     * or for a GLSL older than 130 ({@code legacy}) {@code varying}, which cannot carry an integer.
     */
    public String varyingDeclarations(ShaderStage stage, boolean legacy) {
        StringBuilder sb = new StringBuilder();
        for (var varying : varyings.entrySet()) {
            GlslType type = varying.getValue();
            if (legacy) {
                sb.append("varying ");
            } else {
                if (type.requiresFlat()) {
                    sb.append("flat ");
                }
                sb.append(stage == ShaderStage.VERTEX ? "out " : "in ");
            }
            sb.append(type.glsl()).append(' ').append(varying.getKey()).append(";\n");
        }
        return sb.toString();
    }

    /**
     * Whether any varying is an integer or bool, which a GLSL older than 130 cannot pass between stages.
     */
    public boolean hasIntegerVaryings() {
        return varyings.values().stream().anyMatch(GlslType::requiresFlat);
    }

    /**
     * A hash of everything that decides the GLSL a host builds from this: the sources, samplers, includes, built-ins,
     * inputs and varyings, and whether it is lit and has a glow strength of its own, by which a host picks the light and
     * the glow it hands a pack. Two surfaces with the same hash compile to the same program.
     */
    public String contentHash() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Object part : List.of(vertexSource, fragmentSource, hostSamplers, vertexIncludes, fragmentIncludes,
                    vertexBuiltins, fragmentBuiltins, vertexInputs, varyings, settings.isLit(), setsEmissiveness)) {
                digest.update(part.toString().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing", e);
        }
    }
}
