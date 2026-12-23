package com.lowdragmc.kilagraph.rendertype.nodes.input;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.ShaderFunctionGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslFormat;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderNode;
import com.lowdragmc.lowdraglib2.gui.ui.data.Tooltips;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IOptionDefinitionContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import net.minecraft.network.chat.Component;

/**
 * The world position wrapped into tiles of {@code size} blocks: {@code position} = world mod size (in
 * {@code [0, size)}) and {@code tile} = floor(world / size). For world-aligned textures and noise that must
 * stay put far from the origin — past 16,777,216 blocks a float world position has no fractional bits left,
 * so a pattern fed by it shimmers or freezes; this one is exact at the world border.
 *
 * <p>How: the camera's block is taken mod size in integers ({@code KG_Transforms.CameraBlockPos}), and only then are
 * the small parts — the camera's offset within its block and the camera-relative vertex position — added in
 * float. Nothing large ever enters the float math. The block is first shifted by a positive multiple of size
 * so {@code %} and {@code /} never see a negative operand (GLSL leaves those undefined); the shift is past the
 * world border and keeps the sum under 2^31.</p>
 *
 * <p>The smaller the tile, the more exact {@code position} is (it is a float of magnitude up to size). The
 * per-node preview has no camera, so it wraps the preview mesh's position. Under an Iris shaderpack the camera
 * is the same block's and only the vertex position is reconstructed, so it stays exact there too.</p>
 */
@NodeAttribute(name = "rt_tiled_world_position", group = "rendertype_input", graphTypes = {RenderTypeGraph.class, ShaderFunctionGraph.class})
public class TiledWorldPositionNode extends ShaderNode {
    public static final int DEFAULT_SIZE = 1024;
    /** The largest tile: with its shift (at most 2^25 + size) a camera block stays under 2^31. */
    public static final int MAX_SIZE = 1 << 24;
    /** Past the world border (±30,000,000 blocks): the shift is at least this, so camera + shift is positive. */
    private static final int SHIFT_FLOOR = 1 << 25;

    @Override
    protected Component getNodeTooltip() {
        return Component.translatable("kg.node.rt_tiled_world_position.tooltip");
    }

    @Override
    public void onDefineOptions(IOptionDefinitionContext context) {
        context.addOption("size", Integer.class).withDefaultValue(DEFAULT_SIZE)
                .withTooltips(Tooltips.of("kg.node.rt_tiled_world_position.option.size.tooltip")).build();
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        context.addOutputPort("position", RenderTypeGraphTypes.VEC3);
        context.addOutputPort("tile", RenderTypeGraphTypes.VEC3);
    }

    /** The tile size the node compiles with: the option, clamped to {@code [1, MAX_SIZE]}. */
    public static int clampSize(int size) {
        return Math.max(1, Math.min(MAX_SIZE, size));
    }

    /** How many tiles the camera block is shifted by: the first whole number of tiles past {@link #SHIFT_FLOOR}. */
    public static int shiftTiles(int size) {
        return SHIFT_FLOOR / size + 1;
    }

    @Override
    public void compile(ShaderCompileContext ctx) {
        int size = clampSize(ctx.option("size", Integer.class, DEFAULT_SIZE));
        String sizeF = GlslFormat.f((float) size);
        // injection implies isPreview(), but has the camera — and no preview quad to take vPos from
        if (ctx.isPreview() && !ctx.isInjection()) {
            ctx.output("position", new ShaderExpr("mod(vPos, " + sizeF + ")", GlslType.VEC3));
            ctx.output("tile", new ShaderExpr("floor(vPos / " + sizeF + ")", GlslType.VEC3));
            return;
        }
        int tiles = shiftTiles(size);
        ShaderExpr block = ctx.temp(GlslType.IVEC3,
                ctx.cameraBlockPosInt().code() + " + ivec3(" + (size * tiles) + ")");
        // the vertex's distance into the camera block's tile: [0, size) + offset in its block + camera-relative
        ShaderExpr local = ctx.temp(GlslType.VEC3, "vec3(" + block.code() + " % " + size + ") - "
                + ctx.cameraBlockOffset().code() + " + " + ctx.cameraRelativeWorldPosition().code());
        ShaderExpr whole = ctx.temp(GlslType.VEC3, "floor(" + local.code() + " / " + sizeF + ")");
        ShaderExpr rest = ctx.temp(GlslType.VEC3, local.code() + " - " + whole.code() + " * " + sizeF);
        // A GPU may divide through a reciprocal, an ulp off: the floor is then one tile out and the rest a hair
        // below 0 or at size. Step it back, so position is in [0, size) and tile agrees with it.
        ShaderExpr step = ctx.temp(GlslType.VEC3,
                "step(" + sizeF + ", " + rest.code() + ") + step(0.0, " + rest.code() + ") - 1.0");
        ctx.output("position", new ShaderExpr("(" + rest.code() + " - " + step.code() + " * " + sizeF + ")",
                GlslType.VEC3));
        ctx.output("tile", new ShaderExpr("(vec3(" + block.code() + " / " + size + " - " + tiles + ") + "
                + whole.code() + " + " + step.code() + ")", GlslType.VEC3));
    }

    @Override
    protected String previewOutputPortId() {
        return "position";
    }

    @Override
    public String glslExample() {
        return """
                // size = 1024; shift = 1024 * 32769 (past the world border)
                ivec3 b = CameraBlockPos + ivec3(33555456);
                vec3 p = vec3(b % 1024) - CameraOffset + cameraRelativePos;
                vec3 t = floor(p / 1024.0);
                vec3 r = p - t * 1024.0;
                vec3 s = step(1024.0, r) + step(0.0, r) - 1.0; // a division an ulp off, stepped back
                position = r - s * 1024.0;
                tile = vec3(b / 1024 - 32769) + t + s;""";
    }
}
