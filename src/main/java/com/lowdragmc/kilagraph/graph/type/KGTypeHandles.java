package com.lowdragmc.kilagraph.graph.type;

import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandleHelpers;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector2d;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4d;
import org.joml.Vector4f;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.fluid.FluidResource;
import net.neoforged.neoforge.transfer.item.ItemResource;

/**
 * KilaGraph-defined {@link TypeHandle}s and a {@code Type → TypeHandle} override registry shared
 * across all KilaGraph graphs.
 *
 * <p>Element-typed list ports use {@link #LIST} as the wire type; the actual element type lives
 * on the producing/consuming node as an {@code @Option TypeHandle}.</p>
 */
public final class KGTypeHandles {

    public static final TypeHandle LIST;
    public static final TypeHandle MAP;
    public static final TypeHandle NODE_REF;

    /**
     * Vectors, two to four components.
     *
     * <p>Bound to JOML because LDLib2 already has accessors for {@code Vector2f/3f/4f} — that is
     * what gives these pins an inline value editor and a serialisable embedded constant, which a
     * bare custom type would not have.
     *
     * <p>They live here rather than in a consumer because vector arithmetic is not specific to any
     * one host: EntityStudio needed them first, but "add two vectors" belongs beside "add two
     * floats", not in an animation mod. A consumer that defined its own would also be defining a
     * second, incompatible handle for the same three floats.
     */
    public static final TypeHandle VEC2;
    public static final TypeHandle VEC3;
    public static final TypeHandle VEC4;

    /**
     * The double-precision vectors: JOML {@code Vector2d}/{@code Vector3d}/{@code Vector4d}.
     *
     * <p>For positions in the world. A float has a one-block step past 8.4 million blocks from the
     * origin and a two-block step past 16.8 million, so a position the world itself holds in doubles
     * loses whole blocks on its way through a VEC3. Everything that takes a vector takes these as
     * well, and the vector nodes answer in double whenever a double arrives — see {@link Vectors}.
     * Their ids are saved in graphs, so they never change.
     */
    public static final TypeHandle VEC2D;
    public static final TypeHandle VEC3D;
    public static final TypeHandle VEC4D;

    /**
     * A vector of <em>any</em> width — what the width-polymorphic half of the {@code vector} node
     * group declares, as opposed to the handful of operations that are genuinely three-dimensional.
     *
     * <p><b>This is the pin type telling the truth.</b> Those nodes read however many components
     * arrive and answer in kind, so a VEC3 pin on them was a label that happened to be wrong for two
     * of the three widths it accepted. Now the colour is the documentation: a VECTOR pin takes 2, 3
     * or 4 and answers in kind; a VEC3 pin means the operation really is 3D and will read the first
     * three of anything wider ({@code vector_cross}, {@code vector_rotate_axis},
     * {@code vector_yaw_between}, and the yaw/pitch conversions).
     *
     * <p><b>It resolves to {@code Vector3f} on purpose, and is deliberately not registered as that
     * class's override.</b> The values on the wire stay plain JOML — nothing downstream, and none of
     * the Minecraft interop, has to learn a new representation. The cost is that a Java field typed
     * {@code Vector3f} still resolves to {@link #VEC3}, so a VECTOR port has to be declared
     * imperatively in {@code onDefineDynamicPorts} (see {@code docs/CONVENTIONS.md} §1, which says
     * that is where a port whose handle is not its field type belongs anyway).
     *
     * <p>It persists through {@link Vectors#CODEC}, registered on the type below — the default
     * accessor path would resolve {@code Vector3f} and store exactly three floats.
     */
    public static final TypeHandle VECTOR;

    /**
     * A rotation, as a unit quaternion.
     *
     * <p>Bound to JOML's {@code Quaternionf} for the same reason the vectors are bound to
     * {@code Vector*f}: LDLib2 already has both a syncdata accessor and a configurator for it, so
     * the pin gets an inline editor and a serialisable constant for free, and the value on the wire
     * is the one Minecraft's own transform stack already speaks.
     *
     * <p>Rotations are a type rather than "a VEC4 you promise is normalized" because the two behave
     * differently under every operation that matters — composition is {@code mul}, not componentwise
     * addition, and interpolation is a slerp along the shortest arc. Giving them a pin colour of
     * their own is what stops a Vec4 of Euler angles being wired where a rotation is wanted.
     * {@code quat_to_vec4} / {@code quat_from_vec4} are the deliberate bridge.
     */
    public static final TypeHandle QUAT;

    // Minecraft context/value handles not exposed as constants by LDLib2's TypeHandles.
    // (LDLib2 already registers DIRECTION/BLOCK/ITEM/FLUID/ENTITY_TYPE/ITEM_STACK/FLUID_STACK —
    //  import those from TypeHandles directly; don't re-register.)
    // Accessor-backed (picker + serialization): BLOCK_POS, BLOCK_STATE.
    // Wire-only context (no AccessorRegistries entry → withoutConfigurator path): LEVEL, ENTITY,
    //  PLAYER, BLOCK_ENTITY. All registered via fromType so the identification is the class name
    //  and handleFor() resolves them without an override.
    public static final TypeHandle BLOCK_POS;
    public static final TypeHandle BLOCK_STATE;
    public static final TypeHandle LEVEL;
    public static final TypeHandle ENTITY;
    public static final TypeHandle PLAYER;
    public static final TypeHandle BLOCK_ENTITY;
    /**
     * An item inventory, as NeoForge's {@code ResourceHandler<ItemResource>}.
     *
     * <p>The capability type rather than vanilla's {@code Container} on purpose: it is the one
     * abstraction that covers a chest, a furnace's three slots, a player's inventory, an entity's
     * inventory and any modded machine alike, and it is what hoppers and pipes already speak. A node
     * set built on {@code Container} would work on vanilla blocks and silently fail on every modded
     * one, which is the opposite of what a scripting layer wants.
     *
     * <p>Wire-only, like the other live-object handles — an inventory is resolved from the world by
     * {@code mc_block_container} / {@code mc_entity_container}, never authored as a literal.</p>
     */
    public static final TypeHandle CONTAINER;
    /**
     * A fluid tank, as NeoForge's {@code ResourceHandler<FluidResource>} — the same idea as
     * {@link #CONTAINER} for the other thing blocks store. Vanilla has no fluid-storage abstraction at
     * all, so this one is entirely NeoForge's, which is also why every tank in the game that a graph
     * might care about speaks it.
     */
    public static final TypeHandle FLUID_CONTAINER;
    /** Minecraft's {@code DamageSource}. Wire-only: its type lives in a datapack registry, so there is no default. */
    public static final TypeHandle DAMAGE_SOURCE;
    /**
     * NBT compound tag. LDLib2 has a {@code Tag} accessor and a {@code TagAccessor} widget, so unlike
     * LEVEL/ENTITY this one is a real editable value — it just needed a default before the editor
     * could build a constant for it.
     */
    public static final TypeHandle NBT_COMPOUND;

    // ---- data types whose codec and widget LDLib2 already provides ----------------------------
    //
    // Each of these is two lines of work: fromType mints the handle (identification = class name, so
    // handleFor resolves it with no override) and setCustomDefaultValue keeps an unconnected port's
    // constant from being null. AccessorRegistries already has an entry for every one of them
    // (Identifier, AABB, ChunkPos, Component, and every enum via EnumAccessor), and so does
    // ConfiguratorAccessors — except ChunkPos, which falls back to an empty inspector row rather
    // than crashing.

    /** A namespaced id. Also how this graph models registry keys, tags, biomes and dimensions. */
    public static final TypeHandle RESOURCE_LOCATION;
    /** An axis-aligned bounding box. */
    public static final TypeHandle AABB;
    /** A chunk coordinate pair. */
    public static final TypeHandle CHUNK_POS;
    /** A chat component. Named TEXT rather than COMPONENT to avoid reading as a UI component. */
    public static final TypeHandle TEXT;
    /** Block rotation, for {@code BlockState.rotate}. */
    public static final TypeHandle ROTATION;
    /** Block mirroring, for {@code BlockState.mirror}. */
    public static final TypeHandle MIRROR;
    /** {@code Direction.Axis} — X, Y or Z. */
    public static final TypeHandle AXIS;
    /** Which slot an entity holds or wears something in. */
    public static final TypeHandle EQUIPMENT_SLOT;

    /** Optional overrides: a Java type that should resolve to a specific custom TypeHandle. */
    private static final Map<Type, TypeHandle> OVERRIDES = new ConcurrentHashMap<>();

    /**
     * Overrides that depend on a generic argument, keyed raw type → first type argument.
     *
     * <p>For a family whose raw class is shared by things a graph must not confuse — the one case
     * today is {@code ResourceHandler<ItemResource>} against {@code ResourceHandler<FluidResource>}.
     * @see #handleFor
     */
    private static final Map<Type, Map<Type, TypeHandle>> GENERIC_OVERRIDES = new ConcurrentHashMap<>();

    static {
        VEC2 = jomlType(Vector2f.class, "VEC2", "Vector2", 0xFF7ED3F0, Vector2f::new);
        VEC3 = jomlType(Vector3f.class, "VEC3", "Vector3", 0xFFF3C13A, Vector3f::new);
        VEC4 = jomlType(Vector4f.class, "VEC4", "Vector4", 0xFFE08A3C, Vector4f::new);
        VEC2D = jomlType(Vector2d.class, "VEC2D", "Vector2D", 0xFF4FA3C0, Vector2d::new);
        VEC3D = jomlType(Vector3d.class, "VEC3D", "Vector3D", 0xFFC8981A, Vector3d::new);
        VEC4D = jomlType(Vector4d.class, "VEC4D", "Vector4D", 0xFFB5652A, Vector4d::new);
        QUAT = jomlType(Quaternionf.class, "QUAT", "Quaternion", 0xFFE05C8A, Quaternionf::new);

        // Not through jomlType(): that registers the Java type's override, and Vector3f must keep
        // resolving to VEC3 so that an annotated Vector3f field still means "genuinely 3D".
        VECTOR = TypeHandleHelpers.customType(Vector3f.class, "VECTOR", "Vector");
        TypeHandleHelpers.setCustomColor(VECTOR, 0xFF9B7EDE);
        // Width 3 is the default a fresh pin offers — the width most graphs mean, and the one the
        // editor's width picker starts on.
        TypeHandleHelpers.setCustomDefaultValue(VECTOR, Vector3f::new);
        // On the type rather than on each port: a variable's initial value and a constant node are
        // read back with nothing but the type, and the resolved class's accessor stores exactly three
        // floats (and throws on anything else). A Vector3 is written the same three floats as before,
        // so no saved graph changes.
        TypeHandleHelpers.setCustomCodec(VECTOR, Vectors.CODEC);
        // Client-only editor (a width picker plus that many component fields), referenced lazily so
        // the dedicated server never loads the UI class.
        TypeHandleHelpers.setCustomConfigurable(VECTOR, (valueConfigurable, typeHandle) ->
                com.lowdragmc.kilagraph.graph.ui.VectorConfigurator.build(valueConfigurable));

        LIST = TypeHandleHelpers.customType(List.class, "LIST", "List");
        // No custom default value: LDLib2 would otherwise initialise the embedded constant with
        // an ArrayList, and serialising it fails because List<raw> has no AccessorRegistries entry.
        // List input ports rely on the upstream wire; if unconnected, evaluate() falls back to
        // List.of() at the call site.
        registerOverride(List.class, LIST);

        // MAP mirrors LIST: customType + override, no default constant so the no-configurator path
        // takes over. Backed by Map<Object, Object> at runtime; keyType/valueType options on map
        // nodes drive the actual element typing.
        MAP = TypeHandleHelpers.customType(Map.class, "MAP", "Map");
        registerOverride(Map.class, MAP);
        registerOverride(HashMap.class, MAP);

        // NODE_REF: a reference to another node (by UID), carried by the Cache / CacheClear pair.
        // Same no-configurator path as LIST/MAP — NodeRef has no AccessorRegistries entry, so its
        // ports get no embedded constant and the value flows purely over the wire.
        NODE_REF = TypeHandleHelpers.customType(NodeRef.class, "NODE_REF", "Node Reference");
        registerOverride(NodeRef.class, NODE_REF);

        // Minecraft handles. fromType → identification is the class name, so handleFor(BlockPos.class)
        // etc. resolves to the same handle with no override needed. BlockPos/BlockState have
        // accessors (pickers + serialization); Level/Entity/Player/BlockEntity don't (wire-only).
        BLOCK_POS = TypeHandleHelpers.fromType(BlockPos.class, "BlockPos");
        BLOCK_STATE = TypeHandleHelpers.fromType(BlockState.class, "BlockState");
        // A fromType handle with no registered default answers null from getDefaultValue(), and an
        // unconnected input port builds its constant editor from that — which then NPEs inside
        // BlockPosAccessor/BlockStateAccessor the first time anyone drops the node. Seed both
        // explicitly; KGTypeHandlesGameTest.everyConstantTypeHasANonNullDefault is what pins it.
        TypeHandleHelpers.setCustomDefaultValue(BLOCK_POS, () -> new BlockPos(0, 0, 0));
        TypeHandleHelpers.setCustomDefaultValue(BLOCK_STATE, () -> Blocks.AIR.defaultBlockState());
        LEVEL = TypeHandleHelpers.fromType(Level.class, "Level");
        ENTITY = TypeHandleHelpers.fromType(Entity.class, "Entity");
        PLAYER = TypeHandleHelpers.fromType(Player.class, "Player");
        BLOCK_ENTITY = TypeHandleHelpers.fromType(BlockEntity.class, "BlockEntity");
        // 26.1's transfer API: an inventory is a ResourceHandler<ItemResource> and a tank is a
        // ResourceHandler<FluidResource>. Distinct ids plus a generic override keep them apart —
        // fromType would give both the same identification, since it names the raw class.
        //
        // The ids carry a KG_ prefix because customType registers them in a table LDLib2 shares across
        // every mod using it, and it throws if two mods claim one id for different types. A bare
        // "CONTAINER" is about the most collision-prone string available. (LIST/MAP/VEC* above are
        // unprefixed because they are what the 1.21 branch already stores in saved graphs; these two
        // are new here, so there is nothing to stay compatible with.)
        CONTAINER = TypeHandleHelpers.customType(ResourceHandler.class, "KG_CONTAINER", "Container");
        registerGenericOverride(ResourceHandler.class, ItemResource.class, CONTAINER);
        FLUID_CONTAINER = TypeHandleHelpers.customType(
                ResourceHandler.class, "KG_FLUID_CONTAINER", "FluidContainer");
        registerGenericOverride(ResourceHandler.class, FluidResource.class, FLUID_CONTAINER);
        DAMAGE_SOURCE = TypeHandleHelpers.fromType(DamageSource.class, "DamageSource");
        NBT_COMPOUND = TypeHandleHelpers.fromType(CompoundTag.class, "CompoundTag");
        // Without this the NBT editor cannot open: Constant.init seeds the value from
        // getDefaultValue(), and TagAccessor has nothing to edit when that is null.
        TypeHandleHelpers.setCustomDefaultValue(NBT_COMPOUND, CompoundTag::new);

        // DIRECTION is LDLib2's handle, not ours, and it is the one Minecraft handle LDLib2 minted
        // without a default value — every other one (BLOCK, ITEM, FLUID, ENTITY_TYPE, ITEM_STACK,
        // FLUID_STACK) got a setCustomDefaultValue and Direction did not. The consequence is worse
        // than a null: an enum constant renders through SelectorConfigurator, which displays the
        // first candidate when the value is null WITHOUT writing it back, so a Direction constant
        // node reads "down" in the editor while emitting null. Seeding the default here is what
        // makes a plain Direction constant node behave, and it is the whole difference between one
        // and DirectionConstNode.
        //
        // Safe to do from here because nothing has read the handle's default yet: LDLib2's
        // TypeHandles.init() only mints handles, and defaults are first read when a constant is
        // built — which happens no earlier than the node registry scan, and Kilagraph's constructor
        // calls KGTypeHandles.init() before touching the registry.
        TypeHandleHelpers.setCustomDefaultValue(TypeHandles.DIRECTION, () -> Direction.NORTH);

        RESOURCE_LOCATION = mc(Identifier.class, "Identifier", 0xFFB48EAD,
                () -> Identifier.fromNamespaceAndPath("minecraft", "air"));
        AABB = mc(AABB.class, "AABB", 0xFF88C0D0,
                () -> new AABB(0, 0, 0, 1, 1, 1));
        CHUNK_POS = mc(ChunkPos.class, "ChunkPos", 0xFF81A1C1, () -> new ChunkPos(0, 0));
        TEXT = mc(Component.class, "Text", 0xFFEBCB8B, Component::empty);
        ROTATION = mc(Rotation.class, "Rotation", 0xFFA3BE8C, () -> Rotation.NONE);
        MIRROR = mc(Mirror.class, "Mirror", 0xFF8FBCBB, () -> Mirror.NONE);
        AXIS = mc(Direction.Axis.class, "Axis", 0xFFD08770, () -> Direction.Axis.Y);
        EQUIPMENT_SLOT = mc(EquipmentSlot.class, "EquipmentSlot", 0xFFBF616A,
                () -> EquipmentSlot.MAINHAND);
    }

    private KGTypeHandles() {}

    /**
     * A JOML-backed handle, fully described in the one call that mints it.
     *
     * <p>LDLib2 caches colour, default value and configurator lazily <b>per handle instance</b>, so
     * a property attached after something has already asked for it is silently ignored. The default
     * is not cosmetic either: an unconnected port builds its constant from it and hands it straight
     * to the accessor, which reads {@code .x} off it — one of these without a default is a null
     * dereference the first time anyone drops the node.
     */
    private static TypeHandle jomlType(Class<?> javaType, String id, String display, int colour,
                                       Supplier<Object> defaultValue) {
        TypeHandle handle = TypeHandleHelpers.customType(javaType, id, display);
        TypeHandleHelpers.setCustomColor(handle, colour);
        TypeHandleHelpers.setCustomDefaultValue(handle, defaultValue);
        registerOverride(javaType, handle);
        return handle;
    }

    /**
     * A Minecraft value handle, fully described in the one call that mints it.
     *
     * <p>Same caching hazard as {@link #jomlType}: colour and default are cached lazily per handle
     * instance, so both have to be attached here rather than later. No {@code registerOverride} —
     * {@code fromType} makes the identification the class name, which is exactly what
     * {@link #handleFor} falls through to.
     */
    private static TypeHandle mc(Class<?> javaType, String display, int colour,
                                Supplier<Object> defaultValue) {
        TypeHandle handle = TypeHandleHelpers.fromType(javaType, display);
        TypeHandleHelpers.setCustomColor(handle, colour);
        TypeHandleHelpers.setCustomDefaultValue(handle, defaultValue);
        return handle;
    }

    /** @see #GENERIC_OVERRIDES */
    public static void registerGenericOverride(Type rawType, Type firstArgument, TypeHandle handle) {
        GENERIC_OVERRIDES.computeIfAbsent(rawType, k -> new ConcurrentHashMap<>()).put(firstArgument, handle);
    }

    public static void registerOverride(Type javaType, TypeHandle handle) {
        OVERRIDES.put(javaType, handle);
    }

    /** Resolves a Java {@link Type} to its KilaGraph-canonical {@link TypeHandle}. */
    public static TypeHandle handleFor(Type t) {
        TypeHandle override = OVERRIDES.get(t);
        if (override != null) return override;
        if (t instanceof ParameterizedType pt) {
            // A generic override is consulted before the raw one: NeoForge's transfer API types every
            // inventory as ResourceHandler<T>, so the raw class alone cannot tell an item inventory
            // from a fluid tank, and collapsing them would let a graph wire a tank into an item-count
            // node and read nonsense out of it.
            Map<Type, TypeHandle> byArgument = GENERIC_OVERRIDES.get(pt.getRawType());
            Type[] arguments = pt.getActualTypeArguments();
            if (byArgument != null && arguments.length > 0) {
                override = byArgument.get(arguments[0]);
                if (override != null) return override;
            }
            // Otherwise a ParameterizedType (e.g. List<Float>) collapses to the raw type's handle.
            override = OVERRIDES.get(pt.getRawType());
            if (override != null) return override;
        }
        return TypeHandleHelpers.fromType(t);
    }

    /**
     * The override registered for {@code t}, or null — including when {@code t} itself is null.
     *
     * <p>The null guard is not decoration. {@link #OVERRIDES} is a {@code ConcurrentHashMap}, which
     * throws on a null key rather than answering "absent", and a port's Java type <em>is</em> null
     * whenever its handle resolves to nothing — every {@code EXECUTION_FLOW} pin, for one. So the
     * obvious use of this method, asking a port whether its type is overridden, would otherwise
     * throw on the first exec pin it met.</p>
     */
    @Nullable
    public static TypeHandle lookupOverride(@Nullable Type t) {
        return t == null ? null : OVERRIDES.get(t);
    }

    /** Every vector pin: the any-width {@code VECTOR} and the six concrete ones, float and double. */
    public static boolean isVector(@Nullable TypeHandle handle) {
        return VECTOR.equals(handle) || VEC2.equals(handle) || VEC3.equals(handle) || VEC4.equals(handle)
                || isDoubleVector(handle);
    }

    public static boolean isDoubleVector(@Nullable TypeHandle handle) {
        return VEC2D.equals(handle) || VEC3D.equals(handle) || VEC4D.equals(handle);
    }

    public static void init() {
        // Force static init from elsewhere.
    }
}
