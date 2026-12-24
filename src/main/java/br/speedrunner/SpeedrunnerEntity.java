package br.speedrunner;

import net.minecraft.block.*;
import net.minecraft.block.PortalInfo;
import net.minecraft.entity.*;
import net.minecraft.entity.ai.attributes.AttributeModifierMap;
import net.minecraft.entity.ai.attributes.Attributes;
import net.minecraft.entity.ai.goal.SwimGoal;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.boss.dragon.phase.PhaseType;
import net.minecraft.entity.item.EnderCrystalEntity;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.entity.monster.CreeperEntity;
import net.minecraft.entity.monster.IMob;
import net.minecraft.entity.monster.ZombifiedPiglinEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.entity.ai.brain.memory.MemoryModuleType;
import net.minecraft.entity.monster.AbstractSkeletonEntity;
import net.minecraft.entity.monster.GhastEntity;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.entity.item.BoatEntity;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionUtils;
import net.minecraft.potion.Potions;
import net.minecraft.tileentity.LockableLootTileEntity;
import net.minecraft.util.registry.Registry;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.Biomes;
import net.minecraft.entity.projectile.SnowballEntity;
import net.minecraft.entity.monster.piglin.PiglinEntity;
import net.minecraft.tileentity.AbstractFurnaceTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.RayTraceContext;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.entity.monster.BlazeEntity;
import net.minecraft.entity.monster.EndermanEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.inventory.EquipmentSlotType;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.*;
import net.minecraft.nbt.*;
import net.minecraft.potion.EffectInstance;
import net.minecraft.potion.Effects;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.*;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.text.ChatType;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.world.World;
import net.minecraft.world.gen.Heightmap;
import net.minecraft.world.gen.feature.structure.Structure;
import net.minecraft.world.server.ServerWorld;
import net.minecraft.world.server.TicketType;
import net.minecraftforge.common.util.ITeleporter;

import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;

public class SpeedrunnerEntity extends CreatureEntity {
    public static SpeedrunnerEntity current;
    private static final TicketType<ChunkPos> TICKET =
            TicketType.create("speedrunner", Comparator.comparingLong(ChunkPos::toLong), 100);

    private final Inventory inv = new Inventory(36);
    private final Set<BlockPos> ignored = new HashSet<>();
    private final List<BlockPos> frames = new ArrayList<>();
    private String doing = "começando";
    private BlockPos mineTarget, goal, exploreTo, portalPos;
    private int mineAge, scanIndex, endTicks, crystalShots;
    private int digTicks, stepTicks, pathIndex, calmTicks, eatTicks, placeDelay;
    private final Set<BlockPos> avoid = new HashSet<>();
    private List<BlockPos> path = new ArrayList<>();
    private BlockPos pathGoal, digging, portalBase, lavaTarget, tablePos, furnacePos, waterPos;
    private boolean escaped, villageDone, casting, running;
    private int villageTicks, lavaSearch, furnaceEta, smelting, spawnerScan, spawnerCooldown;
    private BlockPos villagePos, escapeTo, fleeTo, perch, spawner, pool;
    private final Set<BlockPos> looted = new HashSet<>();
    private BoatEntity boat;
    private BlockPos chest, bastion, warped;
    private boolean bastionDone, warpedSearched;
    private int chestTicks, boatTicks, bastionTicks, barterAt, endermanCooldown;
    private int food = 20, waterTicks, lavaTicks, goldTicks;
    private float saturation = 5, exhaustion;
    private Vector3d lastMeal = Vector3d.ZERO;
    private UUID enemy;
    private boolean hunted, lit, finished;

    public SpeedrunnerEntity(EntityType<? extends CreatureEntity> type, World world) {
        super(type, world);
    }

    public static AttributeModifierMap.MutableAttribute createAttributes() {
        return MobEntity.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20)
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 1)
                .add(Attributes.FOLLOW_RANGE, 48);
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new SwimGoal(this));
    }

    @Override
    public boolean canChangeDimensions() {
        return false; // só viaja quando a própria IA decide
    }

    @Override
    public boolean removeWhenFarAway(double d) {
        return false;
    }

    /** Cópia do inventário: 36 espaços, armadura e mãos. */
    public Inventory snapshot() {
        Inventory view = new Inventory(45);
        for (int i = 0; i < inv.getContainerSize(); i++) view.setItem(i, inv.getItem(i).copy());
        int slot = 36;
        for (EquipmentSlotType t : EquipmentSlotType.values()) view.setItem(slot++, getItemBySlot(t).copy());
        return view;
    }

    public String status() {
        BlockPos p = blockPosition();
        return "Fazendo: " + doing + " | " + level.dimension().location().getPath() + " " + p.getX() + " " + p.getY()
                + " " + p.getZ() + " | vida " + (int) getHealth() + " | fome " + food + " | comida guardada " + foodStock() + (hunted ? " | sabe que está sendo caçado" : "");
    }

    private void announce(String msg) {
        getServer().getPlayerList().broadcastMessage(
                new StringTextComponent("<Speedrunner> " + msg), ChatType.SYSTEM, Util.NIL_UUID);
    }

    // ---------------- ciclo principal ----------------

    @Override
    protected void customServerAiStep() {
        ServerWorld world = (ServerWorld) level;
        current = this;
        ChunkPos cp = new ChunkPos(blockPosition());
        world.getChunkSource().addRegionTicket(TICKET, cp, 3, cp);
        world.resetEmptyTime();

        if (tickCount % 20 == 0) updateCompasses();
        if (tickCount % 10 == 0) {
            pickUpItems();
            attractMonsters(world);
            setCustomName(new StringTextComponent("Speedrunner \u2764 " + (int) Math.ceil(getHealth()) + "/20  fome " + food + "/20"));
        }
        calmTicks++;
        if (placeDelay > 0) placeDelay--;
        running = false;
        setSprinting(false);
        hunger();
        drinkFireResistance();
        recoverBoat();
        removeWater();
        if (finished) return;

        if (fightEnemy(world) || fightMonsters(world)) return;
        if (isUsingItem()) stopUsingItem();
        if (eat() || loot(world) || forage(world) || workshop()) return;
        progress(world);
    }

    /** A linha lógica da speedrun: decide o próximo passo pelo que há no inventário. */
    private void progress(ServerWorld world) {
        if (world.dimension() == World.END) {
            theEnd(world);
            return;
        }
        int rods = count(Items.BLAZE_ROD) * 2 + count(Items.BLAZE_POWDER) + count(Items.ENDER_EYE);
        int pearls = count(Items.ENDER_PEARL) + count(Items.ENDER_EYE);
        boolean readyForEnd = (rods >= 12 && pearls >= 12) || !frames.isEmpty();

        if (world.dimension() == World.NETHER) {
            if (pearls < 12) getPearls(world);
            else if (rods < 12) huntBlazes(world);
            else {
                doing = "voltando ao Overworld";
                travelDimension(World.OVERWORLD);
            }
            return;
        }
        boolean goodPick = has(Items.IRON_PICKAXE) || has(Items.DIAMOND_PICKAXE);
        if (world.dimension() == World.OVERWORLD && !escaped) {
            escapeSpawn(world);
            return;
        }
        if (!villageDone && !readyForEnd && (has(Items.STONE_SWORD) || has(Items.IRON_SWORD)) && village(world)) return;
        if (readyForEnd) {
            if (frames.isEmpty() && blocks() < 128)
                gather("juntando blocos para o End", b -> b.getBlock() == Blocks.STONE || b.getBlock() == Blocks.DIRT);
            else stronghold(world);
        } else if (portalPos != null) {
            enterPortal();
        } else if (portalBase != null && count(Items.OBSIDIAN) >= missingFrame().size()) {
            buildPortal(world); // obra começada tem prioridade
        } else if (!goodPick && ((!has(Items.WOODEN_PICKAXE) && !has(Items.STONE_PICKAXE))
                || (count(Items.STICK) < 2 && count(Items.OAK_PLANKS) < 2))) {
            gather("pegando madeira", s -> s.is(BlockTags.LOGS));
        } else if (!goodPick && (!has(Items.STONE_PICKAXE) || !owns(Items.FURNACE, furnacePos))) {
            gather("minerando pedra", s -> s.getBlock() == Blocks.STONE || s.getBlock() == Blocks.COBBLESTONE);
        } else if (count(Items.IRON_INGOT) + count(Items.IRON_ORE) + smelting < ironNeeded()) {
            gather("procurando ferro", s -> s.getBlock() == Blocks.IRON_ORE);
        } else if ((has(Items.IRON_ORE) || has(Items.GOLD_ORE)) && fuel() == null) {
            gather("pegando combustível", s -> s.getBlock() == Blocks.COAL_ORE || s.is(BlockTags.LOGS));
        } else if (!has(Items.FLINT_AND_STEEL)) {
            gather("procurando sílex", s -> s.getBlock() == Blocks.GRAVEL);
        } else if (!has(Items.GOLDEN_HELMET) && count(Items.GOLD_INGOT) + count(Items.GOLD_ORE) < 5 && goldTicks < 2400) {
            goldTicks++;
            gather("procurando ouro", s -> s.getBlock() == Blocks.GOLD_ORE);
        } else {
            portalStrategy(world);
        }
    }

    private int ironNeeded() {
        int n = 0;
        if (!has(Items.IRON_PICKAXE) && !has(Items.DIAMOND_PICKAXE)) n += 3;
        if (!has(Items.SHIELD)) n += 1;
        if (!has(Items.IRON_SWORD) && !has(Items.DIAMOND_SWORD)) n += 2;
        if (!has(Items.FLINT_AND_STEEL)) n += 1;
        if (portalPos == null) n += 3 * Math.max(0, 2 - buckets());
        if (getItemBySlot(EquipmentSlotType.CHEST).isEmpty()) n += 8;
        if (hunted) { // armadura completa quando há caçadores
            if (getItemBySlot(EquipmentSlotType.HEAD).isEmpty()) n += 5;
            if (getItemBySlot(EquipmentSlotType.LEGS).isEmpty()) n += 7;
            if (getItemBySlot(EquipmentSlotType.FEET).isEmpty()) n += 4;
        }
        return n;
    }

    // ---------------- inventário e crafting ----------------

    private int count(Item i) {
        int n = inv.countItem(i);
        for (EquipmentSlotType s : EquipmentSlotType.values())
            if (getItemBySlot(s).getItem() == i) n += getItemBySlot(s).getCount();
        return n;
    }

    private boolean has(Item i) {
        return count(i) > 0;
    }

    private void give(ItemStack stack) {
        ItemStack rest = inv.addItem(stack);
        if (!rest.isEmpty()) spawnAtLocation(rest);
        equipBest();
    }

    private boolean make(Item out, int amount, Object... cost) {
        for (int i = 0; i < cost.length; i += 2)
            if (inv.countItem((Item) cost[i]) < (Integer) cost[i + 1]) return false;
        for (int i = 0; i < cost.length; i += 2) inv.removeItemType((Item) cost[i], (Integer) cost[i + 1]);
        give(new ItemStack(out, amount));
        return true;
    }

    private boolean owns(Item item, BlockPos placed) {
        return has(item) || placed != null;
    }

    private boolean affordable(Object[] recipe) {
        for (int i = 2; i < recipe.length; i += 2)
            if (inv.countItem((Item) recipe[i]) < (Integer) recipe[i + 1]) return false;
        return true;
    }

    private static Object[] recipe(Object... r) {
        return r;
    }

    /** Receitas 2x2: podem ser feitas no inventário, como um player. */
    private void craftSmall() {
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem().is(net.minecraft.tags.ItemTags.LOGS) && count(Items.OAK_PLANKS) < 16) {
                s.shrink(1);
                give(new ItemStack(Items.OAK_PLANKS, 4));
                return;
            }
        }
        if (make(Items.WHEAT, 9, Items.HAY_BLOCK, 1)) return;
        if (make(Items.GOLD_INGOT, 9, Items.GOLD_BLOCK, 1)) return;
        if (count(Items.STICK) < 4 && make(Items.STICK, 4, Items.OAK_PLANKS, 2)) return;
        if (!owns(Items.CRAFTING_TABLE, tablePos) && make(Items.CRAFTING_TABLE, 1, Items.OAK_PLANKS, 4)) return;
        if (!has(Items.FLINT_AND_STEEL)) make(Items.FLINT_AND_STEEL, 1, Items.IRON_INGOT, 1, Items.FLINT, 1);
    }

    /** Próxima receita 3x3 que dá para pagar, em ordem de prioridade. */
    private Object[] nextRecipe() {
        boolean iron = has(Items.IRON_PICKAXE) || has(Items.DIAMOND_PICKAXE);
        List<Object[]> list = new ArrayList<>();
        if (!iron && !has(Items.STONE_PICKAXE)) {
            if (!has(Items.WOODEN_PICKAXE)) list.add(recipe(Items.WOODEN_PICKAXE, 1, Items.OAK_PLANKS, 3, Items.STICK, 2));
            list.add(recipe(Items.STONE_PICKAXE, 1, Items.COBBLESTONE, 3, Items.STICK, 2));
        }
        if (!has(Items.STONE_SWORD) && !has(Items.IRON_SWORD))
            list.add(recipe(Items.STONE_SWORD, 1, Items.COBBLESTONE, 2, Items.STICK, 1));
        if (!owns(Items.FURNACE, furnacePos)) list.add(recipe(Items.FURNACE, 1, Items.COBBLESTONE, 8));
        if (!iron) list.add(recipe(Items.IRON_PICKAXE, 1, Items.IRON_INGOT, 3, Items.STICK, 2));
        else {
            if (portalPos == null && buckets() < 2) list.add(recipe(Items.BUCKET, 1, Items.IRON_INGOT, 3));
            if (!has(Items.DIAMOND_PICKAXE)) list.add(recipe(Items.DIAMOND_PICKAXE, 1, Items.DIAMOND, 3, Items.STICK, 2));
            if (!has(Items.SHIELD)) list.add(recipe(Items.SHIELD, 1, Items.IRON_INGOT, 1, Items.OAK_PLANKS, 6));
            if (!has(Items.IRON_SWORD) && !has(Items.DIAMOND_SWORD)) list.add(recipe(Items.IRON_SWORD, 1, Items.IRON_INGOT, 2, Items.STICK, 1));
            if (!has(Items.GOLDEN_HELMET)) list.add(recipe(Items.GOLDEN_HELMET, 1, Items.GOLD_INGOT, 5));
            // armadura só com o ferro que sobra
            int reserve = (has(Items.FLINT_AND_STEEL) ? 0 : 1) + (has(Items.SHIELD) ? 0 : 1)
                    + 3 * Math.max(0, 2 - buckets());
            Object[][] set = {{EquipmentSlotType.CHEST, Items.IRON_CHESTPLATE, 8}, {EquipmentSlotType.LEGS, Items.IRON_LEGGINGS, 7},
                    {EquipmentSlotType.HEAD, Items.IRON_HELMET, 5}, {EquipmentSlotType.FEET, Items.IRON_BOOTS, 4}};
            for (Object[] a : set)
                if (getItemBySlot((EquipmentSlotType) a[0]).isEmpty() && !has((Item) a[1])
                        && inv.countItem(Items.IRON_INGOT) >= (Integer) a[2] + reserve)
                    list.add(recipe(a[1], 1, Items.IRON_INGOT, a[2]));
        }
        if (has(Items.DIAMOND_PICKAXE)) { // sobra de diamantes vira equipamento
            if (!has(Items.DIAMOND_SWORD)) list.add(recipe(Items.DIAMOND_SWORD, 1, Items.DIAMOND, 2, Items.STICK, 1));
            Object[][] gems = {{EquipmentSlotType.CHEST, Items.DIAMOND_CHESTPLATE, 8},
                    {EquipmentSlotType.LEGS, Items.DIAMOND_LEGGINGS, 7}, {EquipmentSlotType.FEET, Items.DIAMOND_BOOTS, 4}};
            for (Object[] a : gems)
                if (getItemBySlot((EquipmentSlotType) a[0]).getItem() != a[1] && !has((Item) a[1]))
                    list.add(recipe(a[1], 1, Items.DIAMOND, a[2]));
        }
        if (!has(Items.BOW)) list.add(recipe(Items.BOW, 1, Items.STICK, 3, Items.STRING, 3));
        if (count(Items.ARROW) < 32)
            list.add(recipe(Items.ARROW, 4, Items.FLINT, 1, Items.STICK, 1, Items.FEATHER, 1));
        list.add(recipe(Items.BREAD, 1, Items.WHEAT, 3));
        list.add(recipe(Items.GOLD_INGOT, 1, Items.GOLD_NUGGET, 9));
        if (!has(Items.OAK_BOAT) && boat == null) list.add(recipe(Items.OAK_BOAT, 1, Items.OAK_PLANKS, 5));
        for (Object[] x : list) if (affordable(x)) return x;
        return null;
    }

    private static final Item[] SMELTABLE = {Items.IRON_ORE, Items.GOLD_ORE, Items.BEEF, Items.PORKCHOP,
            Items.MUTTON, Items.CHICKEN, Items.RABBIT};

    private Item firstOf(Item... items) {
        for (Item i : items) if (inv.countItem(i) > 0) return i;
        return null;
    }

    private Item fuel() {
        return firstOf(Items.COAL, Items.OAK_PLANKS);
    }

    /** Devolve true enquanto a IA está ocupada na bancada ou na fornalha. */
    private boolean workshop() {
        if (tickCount % 10 == 0 && digging == null) craftSmall();
        if (tablePos != null && (level.getBlockState(tablePos).getBlock() != Blocks.CRAFTING_TABLE
                || tablePos.distSqr(blockPosition()) > 900)) tablePos = null;
        if (furnacePos != null && level.getBlockState(furnacePos).getBlock() != Blocks.FURNACE) furnacePos = null;

        Object[] next = nextRecipe();
        if (next != null && owns(Items.CRAFTING_TABLE, tablePos)) {
            doing = "usando a bancada";
            if (tablePos == null) tablePos = placeStation(Blocks.CRAFTING_TABLE, Items.CRAFTING_TABLE);
            else if (atStation(tablePos) && placeDelay == 0) {
                Object[] cost = Arrays.copyOfRange(next, 2, next.length);
                make((Item) next[0], (Integer) next[1], cost);
                swing(Hand.MAIN_HAND);
                placeDelay = 20;
            }
            return true;
        }

        AbstractFurnaceTileEntity furnace = null;
        if (furnacePos != null) {
            TileEntity te = level.getBlockEntity(furnacePos);
            if (te instanceof AbstractFurnaceTileEntity) furnace = (AbstractFurnaceTileEntity) te;
        }
        boolean loaded = furnace != null && (!furnace.getItem(0).isEmpty() || !furnace.getItem(2).isEmpty());
        smelting = loaded ? furnace.getItem(0).getCount() + furnace.getItem(2).getCount() : 0;
        if (loaded) { // mantém a fornalha funcionando enquanto faz outras coisas
            ChunkPos fc = new ChunkPos(furnacePos);
            ((ServerWorld) level).getChunkSource().addRegionTicket(TICKET, fc, 2, fc);
        }
        boolean ready = loaded && tickCount >= furnaceEta;
        boolean toSmelt = !loaded && firstOf(SMELTABLE) != null && fuel() != null;
        if ((ready || toSmelt) && owns(Items.FURNACE, furnacePos)) {
            doing = ready ? "buscando o que assou" : "colocando para assar";
            if (furnacePos == null) furnacePos = placeStation(Blocks.FURNACE, Items.FURNACE);
            else if (furnace != null && atStation(furnacePos) && tickCount % 10 == 0) operate(furnace);
            return true;
        }

        // recolhe a bancada e a fornalha que não estão mais em uso
        for (BlockPos p : new BlockPos[]{tablePos, loaded ? null : furnacePos}) {
            if (p != null && inReach(p)) {
                mine(p);
                return true;
            }
        }
        return false;
    }

    private void operate(AbstractFurnaceTileEntity f) {
        if (!f.getItem(2).isEmpty()) give(f.removeItemNoUpdate(2));
        Item raw = firstOf(SMELTABLE);
        if (f.getItem(0).isEmpty() && raw != null && fuel() != null) {
            for (int i = 0; i < inv.getContainerSize(); i++)
                if (inv.getItem(i).getItem() == raw) {
                    f.setItem(0, inv.removeItemNoUpdate(i));
                    break;
                }
        }
        boolean lit = level.getBlockState(furnacePos).getValue(AbstractFurnaceBlock.LIT);
        if (!lit && f.getItem(1).isEmpty() && !f.getItem(0).isEmpty()) {
            Item fuel = fuel();
            if (fuel == null) give(f.removeItemNoUpdate(0));
            else {
                int need = fuel == Items.COAL ? (f.getItem(0).getCount() + 7) / 8 : (f.getItem(0).getCount() * 2 + 2) / 3;
                f.setItem(1, inv.removeItemType(fuel, need));
            }
        }
        if (!f.getItem(0).isEmpty()) furnaceEta = tickCount + f.getItem(0).getCount() * 200 + 40;
        f.setChanged();
    }

    private BlockPos placeStation(Block block, Item item) {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos p = blockPosition().relative(d);
            if (level.getBlockState(p).getMaterial().isReplaceable() && level.getFluidState(p).isEmpty()
                    && Pathfinder.floor(level, p.below())) {
                level.setBlockAndUpdate(p, block.defaultBlockState());
                inv.removeItemType(item, 1);
                swing(Hand.MAIN_HAND);
                placeDelay = 10;
                return p;
            }
        }
        mine(blockPosition().relative(getDirection())); // abre espaço
        return null;
    }

    private boolean atStation(BlockPos p) {
        if (!inReach(p) || !canSeeBlock(p, RayTraceContext.FluidMode.NONE)) {
            moveToward(p, 1.5);
            return false;
        }
        getNavigation().stop();
        getLookControl().setLookAt(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
        return true;
    }

    private void equipBest() {
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem() == Items.SHIELD && getOffhandItem().isEmpty()) {
                setItemSlot(EquipmentSlotType.OFFHAND, s.copy());
                inv.setItem(i, ItemStack.EMPTY);
            } else if (s.getItem() instanceof ArmorItem) {
                ArmorItem a = (ArmorItem) s.getItem();
                ItemStack old = getItemBySlot(a.getSlot());
                boolean better = old.isEmpty() || old.getItem() instanceof ArmorItem
                        && ((ArmorItem) old.getItem()).getDefense() < a.getDefense();
                // o capacete de ouro fica sempre, para não irritar os piglins
                if (old.getItem() != Items.GOLDEN_HELMET && (better || s.getItem() == Items.GOLDEN_HELMET)) {
                    setItemSlot(a.getSlot(), s.copy());
                    inv.setItem(i, old.copy());
                }
            }
        }
    }

    private void hold(Item... options) {
        for (Item item : options) {
            if (getMainHandItem().getItem() == item) return;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack s = inv.getItem(i);
                if (s.getItem() == item) {
                    ItemStack old = getMainHandItem().copy();
                    setItemSlot(EquipmentSlotType.MAINHAND, s.copy());
                    inv.setItem(i, old);
                    return;
                }
            }
        }
    }

    private void pickUpItems() {
        for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(2.5))) {
            if (e.isAlive() && !(getUUID().equals(e.getThrower()) && e.tickCount < 600)) {
                ItemStack rest = inv.addItem(e.getItem().copy());
                if (rest.isEmpty()) e.remove();
                else e.setItem(rest);
                equipBest();
            }
        }
    }

    // ---------------- mineração e movimento ----------------

    private void gather(String what, Predicate<BlockState> wanted) {
        doing = what;
        if (mineTarget != null && (!wanted.test(level.getBlockState(mineTarget)) || ++mineAge > 1800)) {
            if (mineAge > 1800) ignored.add(mineTarget);
            mineTarget = null;
        }
        if (mineTarget == null && tickCount % 20 == 0) {
            mineTarget = findBlock(wanted);
            mineAge = 0;
        }
        if (mineTarget == null) {
            explore();
            return;
        }
        if (inReach(mineTarget)) mine(mineTarget);
        else moveToward(mineTarget, 3);
    }

    private boolean inReach(BlockPos p) {
        return getEyePosition(1).distanceTo(Vector3d.atCenterOf(p)) <= 4.5;
    }

    private BlockRayTraceResult ray(Vector3d to, RayTraceContext.FluidMode fluids) {
        return level.clip(new RayTraceContext(getEyePosition(1), to, RayTraceContext.BlockMode.OUTLINE, fluids, this));
    }

    /** Verdadeiro se o centro ou alguma face do bloco aparece na linha de visão. */
    private boolean canSeeBlock(BlockPos p, RayTraceContext.FluidMode fluids) {
        Vector3d c = Vector3d.atCenterOf(p);
        for (int i = -1; i < 6; i++) {
            Vector3d to = c;
            if (i >= 0) {
                Direction d = Direction.values()[i];
                to = c.add(d.getStepX() * 0.45, d.getStepY() * 0.45, d.getStepZ() * 0.45);
            }
            BlockRayTraceResult hit = ray(to, fluids);
            if (hit.getType() != RayTraceResult.Type.MISS && hit.getBlockPos().equals(p)) return true;
        }
        return false;
    }

    /** Quebra como um player: precisa alcançar e ver; se algo tapa a visão, quebra o que está na frente. */
    private void mine(BlockPos target) {
        if (!inReach(target)) return;
        BlockPos p = target;
        if (!canSeeBlock(p, RayTraceContext.FluidMode.NONE)) {
            p = ray(Vector3d.atCenterOf(target), RayTraceContext.FluidMode.NONE).getBlockPos();
            if (!inReach(p)) return;
        }
        if (!breakable(p)) return;
        if (!p.equals(digging)) {
            stopDigging();
            digging = p.immutable();
        }
        BlockState state = level.getBlockState(p);
        hold(Items.DIAMOND_PICKAXE, Items.IRON_PICKAXE, Items.STONE_PICKAXE, Items.WOODEN_PICKAXE);
        ItemStack tool = getMainHandItem();
        boolean harvest = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
        float need = state.getDestroySpeed(level, p) * (harvest ? 30 : 100) / Math.max(1, tool.getDestroySpeed(state));
        getNavigation().stop();
        getLookControl().setLookAt(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
        if (digTicks % 5 == 0) swing(Hand.MAIN_HAND);
        stepTicks = 0;
        if (++digTicks >= need) {
            if (harvest)
                for (ItemStack drop : Block.getDrops(state, (ServerWorld) level, p, level.getBlockEntity(p), this, tool))
                    give(drop);
            level.destroyBlock(p, false);
            if (state.getDestroySpeed(level, p) != 0 || !state.isAir()) wear(1);
            exhaustion += 0.005F;
            stopDigging();
        } else {
            level.destroyBlockProgress(getId(), p, (int) (digTicks * 10 / need));
        }
    }

    private void stopDigging() {
        if (digging != null) level.destroyBlockProgress(getId(), digging, -1);
        digging = null;
        digTicks = 0;
    }

    private BlockPos findBlock(Predicate<BlockState> wanted) {
        return findBlock(wanted, p -> true);
    }

    private BlockPos findBlock(Predicate<BlockState> wanted, Predicate<BlockPos> where) {
        BlockPos me = blockPosition(), best = null;
        double bestDist = Double.MAX_VALUE;
        int low = 5, high = Math.min(250, me.getY() + 10);
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int x = -20; x <= 20; x++)
            for (int z = -20; z <= 20; z++)
                for (int y = low; y <= high; y++) {
                    m.set(me.getX() + x, y, me.getZ() + z);
                    double d = m.distSqr(me);
                    if (d < bestDist && wanted.test(level.getBlockState(m)) && !ignored.contains(m) && where.test(m)) {
                        best = m.immutable();
                        bestDist = d;
                    }
                }
        return best;
    }

    private boolean breakable(BlockPos p) {
        BlockState s = level.getBlockState(p);
        return !s.isAir() && s.getDestroySpeed(level, p) >= 0 && s.getFluidState().isEmpty()
                && s.getBlock() != Blocks.END_PORTAL_FRAME && s.getBlock() != Blocks.NETHER_PORTAL;
    }

    private void explore() {
        if (exploreTo == null || distanceToSqr(exploreTo.getX(), getY(), exploreTo.getZ()) < 25 || tickCount % 1200 == 0) {
            double a = random.nextDouble() * Math.PI * 2;
            int x = (int) (getX() + Math.cos(a) * 80), z = (int) (getZ() + Math.sin(a) * 80);
            int y = level.dimension() == World.OVERWORLD ? surface(x, z) : blockPosition().getY();
            if (level.dimension() == World.OVERWORLD && doing.contains("diamantes")) y = 11;
            exploreTo = new BlockPos(x, y, z);
        }
        moveToward(exploreTo, 3);
    }

    private int surface(int x, int z) {
        level.getChunk(x >> 4, z >> 4);
        return level.getHeight(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    private static final Item[] BUILDING = {Items.COBBLESTONE, Items.DIRT, Items.NETHERRACK, Items.STONE,
            Items.BLACKSTONE, Items.END_STONE, Items.OAK_PLANKS};

    private Item buildingItem() {
        for (Item i : BUILDING) if (inv.countItem(i) > 0) return i;
        return null;
    }

    /** Coloca um bloco do inventário, um de cada vez. */
    private boolean placeBlock(BlockPos p) {
        Item item = buildingItem();
        if (item == null || placeDelay > 0 || !inReach(p) || !level.getBlockState(p).getMaterial().isReplaceable())
            return false;
        BlockState state = ((BlockItem) item).getBlock().defaultBlockState();
        if (!level.isUnobstructed(state, p, net.minecraft.util.math.shapes.ISelectionContext.empty())) return false;
        level.setBlockAndUpdate(p, state);
        inv.removeItemType(item, 1);
        swing(Hand.MAIN_HAND);
        placeDelay = 5;
        return true;
    }

    /** Segue um caminho A*, cavando e colocando blocos quando o caminho pede. */
    private void moveToward(BlockPos target, double radius) {
        boolean far = Math.sqrt(blockPosition().distSqr(target)) > 40;
        boolean changed = pathGoal == null || pathGoal.distSqr(target) > 4;
        if (changed || pathIndex >= path.size()) {
            if (tickCount % 10 != 0 || !isOnGround() && !isInWater()) return;
            BlockPos aim = target;
            double dx = target.getX() - getX(), dz = target.getZ() - getZ(), flat = Math.sqrt(dx * dx + dz * dz);
            if (far && flat > 32) { // destino longe: vai por etapas
                int x = (int) (getX() + dx / flat * 24), z = (int) (getZ() + dz / flat * 24);
                int y = level.dimension() == World.OVERWORLD && target.getY() > 50 ? surface(x, z) : blockPosition().getY();
                aim = new BlockPos(x, y, z);
                radius = 4;
            }
            path = Pathfinder.find(level, blockPosition(), aim, radius, buildingItem() != null, avoid);
            pathGoal = target;
            pathIndex = 0;
            stepTicks = 0;
            return;
        }
        follow();
    }

    private void follow() {
        BlockPos n = path.get(pathIndex), me = blockPosition();
        double dx = n.getX() + 0.5 - getX(), dz = n.getZ() + 0.5 - getZ(), flat = Math.sqrt(dx * dx + dz * dz);
        if (flat < 0.4 && Math.abs(n.getY() - getY()) < 0.7) {
            pathIndex++;
            stepTicks = 0;
            return;
        }
        if (++stepTicks > 60 || flat > 3 || Math.abs(n.getY() - getY()) > 5) { // travou ou saiu do caminho
            avoid.add(n);
            if (avoid.size() > 60) avoid.clear();
            path.clear();
            stopDigging();
            return;
        }
        boolean pillar = n.getX() == me.getX() && n.getZ() == me.getZ() && n.getY() > me.getY();
        // libera a passagem, de cima para baixo
        List<BlockPos> clear = new ArrayList<>();
        if (n.getY() > me.getY()) clear.add(me.above(2));
        if (n.getY() < me.getY() && !pillar) clear.add(n.above(2));
        clear.add(n.above());
        if (!pillar) clear.add(n);
        for (BlockPos c : clear) {
            if (!Pathfinder.open(level, c)) {
                getMoveControl().setWantedPosition(getX(), getY(), getZ(), 0);
                mine(c);
                return;
            }
        }
        if (pillar) {
            if (isOnGround()) getJumpControl().jump();
            else if (getY() > n.getY() - 0.05) placeBlock(n.below());
            return;
        }
        if (!Pathfinder.floor(level, n.below())) placeBlock(n.below()); // ponte ou degrau
        getMoveControl().setWantedPosition(n.getX() + 0.5, n.getY(), n.getZ() + 0.5, running ? 1.3 : 1.0);
        setSprinting(running);
        if (running && isOnGround() && n.getY() == me.getY() && pathIndex + 2 < path.size()
                && path.get(pathIndex + 2).getY() == n.getY()) getJumpControl().jump();
        if (n.getY() > getY() + 0.6 && isOnGround() && flat < 1.4) getJumpControl().jump();
    }

    // ---------------- Nether ----------------

    /** Enche o balde, joga água na lava e minera a obsidiana com a picareta de diamante. */
    private void getObsidian(ServerWorld world) {
        if (!has(Items.WATER_BUCKET)) {
            if (inv.countItem(Items.BUCKET) == 0 && !make(Items.BUCKET, 1, Items.IRON_INGOT, 3)) {
                gather("ferro para o balde", b -> b.getBlock() == Blocks.IRON_ORE);
                return;
            }
            doing = "enchendo o balde de água";
            if (goal == null && tickCount % 20 == 0)
                goal = findBlock(s -> s.getBlock() == Blocks.WATER && s.getFluidState().isSource());
            if (goal == null) explore();
            else if (inReach(goal) && canSeeBlock(goal, RayTraceContext.FluidMode.SOURCE_ONLY)) {
                if (inv.removeItemType(Items.BUCKET, 1).isEmpty()) make(Items.BUCKET, 1, Items.IRON_INGOT, 3);
                else give(new ItemStack(Items.WATER_BUCKET));
                goal = null;
            } else moveToward(goal, 3);
            return;
        }
        doing = "fazendo obsidiana (" + count(Items.OBSIDIAN) + "/14)";
        if (waterPos != null) return; // esperando a água agir
        if (lavaTarget != null && level.getBlockState(lavaTarget).getBlock() != Blocks.OBSIDIAN
                && !level.getFluidState(lavaTarget).is(FluidTags.LAVA)) lavaTarget = null;
        if (lavaTarget != null && ++lavaTicks > 600) { // não conseguiu: tenta outra
            ignored.add(lavaTarget);
            lavaTarget = null;
        }
        if (lavaTarget == null && tickCount % 20 == 0) {
            List<BlockPos> frame = portalBase == null ? Collections.emptyList() : framePositions();
            lavaTarget = findBlock(s -> s.getBlock() == Blocks.OBSIDIAN, p -> !frame.contains(p));
            if (lavaTarget == null)
                lavaTarget = findBlock(s -> s.getFluidState().is(FluidTags.LAVA) && s.getFluidState().isSource(),
                        p -> Pathfinder.open(level, p.above()) || level.getFluidState(p.above()).isEmpty()
                                && level.getBlockState(p.above()).getMaterial().isReplaceable());
            lavaTicks = 0;
        }
        if (lavaTarget == null) {
            if (exploreTo == null || exploreTo.getY() > 11 || blockPosition().distSqr(exploreTo) < 16)
                exploreTo = new BlockPos(getX() + random.nextInt(61) - 30, 11, getZ() + random.nextInt(61) - 30);
            moveToward(exploreTo, 3);
            return;
        }
        if (level.getBlockState(lavaTarget).getBlock() == Blocks.OBSIDIAN) {
            if (inReach(lavaTarget)) mine(lavaTarget);
            else moveToward(lavaTarget, 2.5);
            return;
        }
        if (inReach(lavaTarget) && canSeeBlock(lavaTarget, RayTraceContext.FluidMode.SOURCE_ONLY)) {
            pourWater(world, lavaTarget);
            return;
        }
        BlockPos spot = null; // procura uma borda segura de onde dê para ver a lava
        for (int x = -2; x <= 2; x++)
            for (int z = -2; z <= 2; z++)
                for (int y = 1; y <= 2; y++) {
                    BlockPos c = lavaTarget.offset(x, y, z);
                    if (Pathfinder.open(world, c) && Pathfinder.open(world, c.above()) && Pathfinder.floor(world, c.below())
                            && (spot == null || c.distSqr(blockPosition()) < spot.distSqr(blockPosition()))) spot = c;
                }
        if (spot != null && blockPosition().distSqr(spot) > 1) moveToward(spot, 0.5);
        else if (inReach(lavaTarget)) mine(ray(Vector3d.atCenterOf(lavaTarget), RayTraceContext.FluidMode.NONE).getBlockPos());
        else moveToward(lavaTarget.above(), 1.5);
    }

    private void pourWater(ServerWorld world, BlockPos lava) {
        hold(Items.WATER_BUCKET);
        getNavigation().stop();
        getLookControl().setLookAt(lava.getX() + 0.5, lava.getY() + 1, lava.getZ() + 0.5);
        swing(Hand.MAIN_HAND);
        waterPos = lava.above();
        waterTicks = 15;
        world.setBlockAndUpdate(waterPos, Blocks.WATER.defaultBlockState());
        world.setBlockAndUpdate(lava, Blocks.OBSIDIAN.defaultBlockState());
        lavaTicks = 0;
    }

    /** Recolhe a água com o balde. */
    private void removeWater() {
        if (waterPos == null || --waterTicks > 0) return;
        if (level.getBlockState(waterPos).getBlock() == Blocks.WATER)
            level.setBlockAndUpdate(waterPos, Blocks.AIR.defaultBlockState());
        waterPos = null;
    }

    private List<BlockPos> framePositions() {
        List<BlockPos> frame = new ArrayList<>();
        for (int x = -1; x <= 2; x++) frame.add(portalBase.offset(x, -1, 0));
        for (int y = 0; y <= 2; y++) {
            frame.add(portalBase.offset(-1, y, 0));
            frame.add(portalBase.offset(2, y, 0));
        }
        for (int x = -1; x <= 2; x++) frame.add(portalBase.offset(x, 3, 0));
        return frame;
    }

    private List<BlockPos> missingFrame() {
        List<BlockPos> missing = framePositions();
        missing.removeIf(p -> level.getBlockState(p).getBlock() == Blocks.OBSIDIAN);
        return missing;
    }

    /** Monta a moldura 4x5 com 14 obsidianas, um bloco por vez, e acende. */
    private void buildPortal(ServerWorld world) {
        doing = "construindo o portal";
        if (portalBase == null) {
            if (!isOnGround()) return;
            portalBase = blockPosition().offset(0, 0, -2);
        }
        BlockPos stand = portalBase.offset(0, 0, 2);
        if (blockPosition().distSqr(stand) > 2) {
            moveToward(stand, 0.5);
            return;
        }
        for (BlockPos p : missingFrame()) {
            if (!world.getBlockState(p).getMaterial().isReplaceable()) {
                mine(p);
            } else if (placeDelay == 0 && inReach(p)) {
                if (inv.removeItemType(Items.OBSIDIAN, 1).isEmpty()) return; // busca mais, sem perder a obra
                getLookControl().setLookAt(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
                swing(Hand.MAIN_HAND);
                world.setBlockAndUpdate(p, Blocks.OBSIDIAN.defaultBlockState());
                placeDelay = 10;
            }
            return;
        }
        for (int x = 0; x <= 1; x++)
            for (int y = 0; y <= 2; y++) {
                BlockPos p = portalBase.offset(x, y, 0);
                if (!world.isEmptyBlock(p)) {
                    mine(p);
                    return;
                }
            }
        hold(Items.FLINT_AND_STEEL);
        swing(Hand.MAIN_HAND);
        wear(1);
        for (int x = 0; x <= 1; x++)
            for (int y = 0; y <= 2; y++)
                world.setBlock(portalBase.offset(x, y, 0), Blocks.NETHER_PORTAL.defaultBlockState()
                        .setValue(NetherPortalBlock.AXIS, Direction.Axis.X), 18);
        portalPos = portalBase;
        portalBase = null;
        announce("Portal pronto. Indo para o Nether!");
    }

    private void enterPortal() {
        doing = "entrando no portal";
        if (distanceToSqr(Vector3d.atCenterOf(portalPos)) > 3) moveToward(portalPos, 0.5);
        else travelDimension(World.NETHER);
    }

    private void travelDimension(RegistryKey<World> key) {
        ServerWorld dest = getServer().getLevel(key);
        BlockPos spot;
        if (key == World.NETHER) {
            spot = safeSpot(dest, blockPosition().getX() / 8, blockPosition().getZ() / 8);
        } else if (key == World.END) {
            spot = new BlockPos(100, 49, 0);
            dest.getChunk(spot);
            for (BlockPos p : BlockPos.betweenClosed(spot.offset(-2, -1, -2), spot.offset(2, -1, 2)))
                dest.setBlockAndUpdate(p.immutable(), Blocks.OBSIDIAN.defaultBlockState());
        } else {
            spot = portalPos != null ? portalPos : dest.getSharedSpawnPos();
        }
        stopDigging();
        mineTarget = goal = exploreTo = lavaTarget = pathGoal = tablePos = furnacePos = perch = spawner = fleeTo = pool = null;
        spawnerScan = smelting = 0;
        casting = false;
        recoverBoatNow();
        chest = bastion = warped = null;
        warpedSearched = false;
        looted.clear();
        path.clear();
        avoid.clear();
        ignored.clear();
        getNavigation().stop();
        ChunkPos cp = new ChunkPos(spot);
        dest.getChunkSource().addRegionTicket(TICKET, cp, 3, cp);
        dest.resetEmptyTime();
        Vector3d pos = new Vector3d(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        Entity moved = changeDimension(dest, new ITeleporter() {
            @Override
            public PortalInfo getPortalInfo(Entity e, ServerWorld w, Function<ServerWorld, PortalInfo> def) {
                return new PortalInfo(pos, Vector3d.ZERO, yRot, xRot);
            }
        });
        if (moved instanceof SpeedrunnerEntity) current = (SpeedrunnerEntity) moved;
    }

    private BlockPos safeSpot(ServerWorld w, int x, int z) {
        w.getChunk(x >> 4, z >> 4);
        for (int y = 34; y < 100; y++) {
            BlockPos p = new BlockPos(x, y, z);
            if (w.getBlockState(p.below()).getMaterial().blocksMotion() && w.isEmptyBlock(p) && w.isEmptyBlock(p.above()))
                return p;
        }
        BlockPos p = new BlockPos(x, 70, z);
        w.setBlockAndUpdate(p.below(), Blocks.OBSIDIAN.defaultBlockState());
        w.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
        w.setBlockAndUpdate(p.above(), Blocks.AIR.defaultBlockState());
        return p;
    }

    private void huntBlazes(ServerWorld world) {
        List<BlazeEntity> blazes = world.getEntitiesOfClass(BlazeEntity.class, getBoundingBox().inflate(24),
                b -> b.isAlive() && canSee(b));
        if (spawner != null && world.getBlockState(spawner).getBlock() != Blocks.SPAWNER) spawner = null;
        if (spawner != null) runSpawner(world);
        if (!blazes.isEmpty()) {
            doing = "lutando com blazes";
            BlazeEntity b = blazes.get(0);
            if (attack(b) && !b.isAlive()) give(new ItemStack(Items.BLAZE_ROD));
            return;
        }
        if (spawner != null) {
            doing = "no spawner de blazes";
            if (blockPosition().distSqr(spawner) > 49) moveToward(spawner, 5);
            return;
        }
        doing = "procurando a fortaleza";
        if (goal == null) goal = world.findNearestMapFeature(Structure.NETHER_BRIDGE, blockPosition(), 100, false);
        if (goal == null) {
            explore();
            return;
        }
        if (distanceToSqr(goal.getX(), getY(), goal.getZ()) > 3600 && spawnerScan == 0) {
            moveToward(new BlockPos(goal.getX(), 64, goal.getZ()), 3);
            return;
        }
        doing = "procurando o spawner de blazes";
        int side = 13;
        int cx = (goal.getX() >> 4) + spawnerScan % side - 6, cz = (goal.getZ() >> 4) + spawnerScan / side - 6;
        spawnerScan = (spawnerScan + 1) % (side * side);
        world.getChunk(cx, cz);
        for (BlockPos p : BlockPos.betweenClosed(cx * 16, 32, cz * 16, cx * 16 + 15, 100, cz * 16 + 15)) {
            TileEntity te = world.getBlockState(p).getBlock() == Blocks.SPAWNER ? world.getBlockEntity(p) : null;
            if (te != null && te.save(new CompoundNBT()).getCompound("SpawnData").getString("id")
                    .equals("minecraft:blaze")) spawner = p.immutable();
        }
    }

    private boolean playerWithin(ServerWorld world, double range) {
        for (PlayerEntity p : world.players())
            if (!p.isSpectator() && distanceToSqr(p) < range * range) return true;
        return false;
    }

    /** O spawner do jogo só liga com players; aqui a IA também o ativa a até 16 blocos. */
    private void runSpawner(ServerWorld world) {
        if (tickCount < spawnerCooldown || blockPosition().distSqr(spawner) > 256 || playerWithin(world, 24)) return;
        if (world.getEntitiesOfClass(BlazeEntity.class, new net.minecraft.util.math.AxisAlignedBB(spawner).inflate(8)).size() >= 3)
            return;
        BlockPos p = spawner.offset(random.nextInt(9) - 4, random.nextInt(2), random.nextInt(9) - 4);
        if (!world.isEmptyBlock(p) || !world.isEmptyBlock(p.above())) return;
        BlazeEntity b = EntityType.BLAZE.create(world);
        b.moveTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, 0, 0);
        world.addFreshEntity(b);
        spawnerCooldown = tickCount + 200 + random.nextInt(400);
    }

    private void huntEndermen(ServerWorld world) {
        List<EndermanEntity> list = world.getEntitiesOfClass(EndermanEntity.class,
                getBoundingBox().inflate(48, 24, 48), Entity::isAlive);
        list.sort(Comparator.comparingDouble(this::distanceToSqr));
        if (!list.isEmpty()) {
            doing = "matando endermen";
            EndermanEntity e = list.get(0);
            if (distanceToSqr(e) > 100) moveToward(e.blockPosition(), 3);
            else boatFight(e);
            return;
        }
        Biome forest = getServer().registryAccess().registryOrThrow(Registry.BIOME_REGISTRY).get(Biomes.WARPED_FOREST);
        if (!warpedSearched) {
            warped = world.findNearestBiome(forest, blockPosition(), 1600, 16);
            warpedSearched = true;
        }
        if (warped != null && world.getBiome(blockPosition()) != forest) {
            doing = "indo até a floresta distorcida";
            moveToward(new BlockPos(warped.getX(), blockPosition().getY(), warped.getZ()), 4);
            return;
        }
        doing = "procurando endermen na floresta distorcida";
        if (tickCount >= endermanCooldown) summonEnderman(world);
        explore();
    }

    /** Se não houver endermen por perto, invoca um (no máximo um por minuto). */
    private void summonEnderman(ServerWorld world) {
        for (int i = 0; i < 20; i++) {
            BlockPos p = blockPosition().offset(random.nextInt(25) - 12, random.nextInt(7) - 3, random.nextInt(25) - 12);
            if (!Pathfinder.floor(world, p.below()) || !world.getFluidState(p.below()).isEmpty()
                    || !world.isEmptyBlock(p) || !world.isEmptyBlock(p.above()) || !world.isEmptyBlock(p.above(2))) continue;
            EndermanEntity e = EntityType.ENDERMAN.create(world);
            e.moveTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, 0, 0);
            world.addFreshEntity(e);
            endermanCooldown = tickCount + 1200;
            return;
        }
    }

    /** Coloca o barco entre a IA e o mob, espera ele entrar e então ataca. */
    private boolean boatFight(MobEntity mob) {
        if (!mob.isPassenger() && boat == null && has(Items.OAK_BOAT) && isOnGround() && distanceToSqr(mob) < 64
                && distanceToSqr(mob) > 6) {
            Vector3d at = position().add(mob.position().subtract(position()).normalize().scale(1.8));
            boat = new BoatEntity(level, at.x, getY(), at.z);
            level.addFreshEntity(boat);
            inv.removeItemType(Items.OAK_BOAT, 1);
            if (getMainHandItem().getItem() == Items.OAK_BOAT) getMainHandItem().shrink(1);
            swing(Hand.MAIN_HAND);
            boatTicks = 0;
            mob.setTarget(this);
        }
        if (boat != null && !mob.isPassenger() && boatTicks < 100 && distanceToSqr(mob) > 6) {
            getNavigation().stop();
            getLookControl().setLookAt(mob, 30, 30);
            return false;
        }
        return attack(mob);
    }

    private void recoverBoatNow() {
        if (boat != null && boat.isAlive()) {
            boat.remove();
            give(new ItemStack(Items.OAK_BOAT));
        }
        boat = null;
    }

    private void recoverBoat() {
        if (boat == null) return;
        if (!boat.isAlive()) {
            boat = null;
        } else if (++boatTicks > 160 && boat.getPassengers().isEmpty()) {
            boat.remove();
            boat = null;
            give(new ItemStack(Items.OAK_BOAT));
        }
    }

    // a IA nunca fica presa no próprio barco
    public boolean startRiding(Entity vehicle, boolean force) {
        return !(vehicle instanceof BoatEntity) && super.startRiding(vehicle, force);
    }

    private int gold() {
        return count(Items.GOLD_INGOT) + 9 * count(Items.GOLD_BLOCK) + count(Items.GOLD_NUGGET) / 9;
    }

    private void angerPiglins(ServerWorld world) {
        for (PiglinEntity p : world.getEntitiesOfClass(PiglinEntity.class, getBoundingBox().inflate(12), x -> x.canSee(this)))
            p.getBrain().setMemoryWithExpiry(MemoryModuleType.ANGRY_AT, getUUID(), 600L);
    }

    /** Pérolas: troca ouro com piglins ou, sem essa opção, mata endermen. */
    private void getPearls(ServerWorld world) {
        boolean helmet = getItemBySlot(EquipmentSlotType.HEAD).getItem() == Items.GOLDEN_HELMET;
        List<ItemEntity> loot = world.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(12),
                i -> i.getItem().getItem() == Items.ENDER_PEARL || fireResistance(i.getItem()) != null);
        if (!loot.isEmpty()) {
            moveToward(loot.get(0).blockPosition(), 1);
            return;
        }
        if (helmet && count(Items.GOLD_INGOT) > 0) {
            List<PiglinEntity> piglins = world.getEntitiesOfClass(PiglinEntity.class, getBoundingBox().inflate(24),
                    x -> x.isAlive() && !x.isBaby() && canSee(x));
            piglins.sort(Comparator.comparingDouble(this::distanceToSqr));
            if (!piglins.isEmpty()) {
                barter(world, piglins.get(0));
                return;
            }
        }
        if (helmet && !bastionDone) visitBastion(world);
        else huntEndermen(world);
    }

    private void barter(ServerWorld world, PiglinEntity piglin) {
        doing = "trocando ouro com piglins";
        if (distanceToSqr(piglin) > 36) {
            moveToward(piglin.blockPosition(), 4);
            return;
        }
        getLookControl().setLookAt(piglin, 30, 30);
        if (tickCount < barterAt || !piglin.getOffhandItem().isEmpty()) return;
        inv.removeItemType(Items.GOLD_INGOT, 1);
        if (getMainHandItem().getItem() == Items.GOLD_INGOT) getMainHandItem().shrink(1);
        ItemEntity ingot = new ItemEntity(world, getX(), getEyeY() - 0.3, getZ(), new ItemStack(Items.GOLD_INGOT));
        ingot.setThrower(getUUID());
        ingot.setDeltaMovement(piglin.position().subtract(position()).normalize().scale(0.3));
        world.addFreshEntity(ingot);
        swing(Hand.MAIN_HAND);
        barterAt = tickCount + 160;
    }

    private void visitBastion(ServerWorld world) {
        if (bastion == null) bastion = world.findNearestMapFeature(Structure.BASTION_REMNANT, blockPosition(), 100, false);
        if (bastion == null || ++bastionTicks > 7200 || distanceToSqr(bastion.getX(), getY(), bastion.getZ()) > 600 * 600) {
            bastionDone = true;
            return;
        }
        if (distanceToSqr(bastion.getX(), getY(), bastion.getZ()) > 48 * 48) {
            doing = "indo até o bastião";
            moveToward(new BlockPos(bastion.getX(), 50, bastion.getZ()), 4);
            return;
        }
        if (gold() >= 32) {
            explore(); // já tem ouro: procura piglins para trocar
            return;
        }
        if (mineTarget != null && level.getBlockState(mineTarget).getBlock() == Blocks.GOLD_BLOCK
                && inReach(mineTarget)) angerPiglins(world);
        gather("pegando ouro no bastião",
                b -> b.getBlock() == Blocks.GOLD_BLOCK || b.getBlock() == Blocks.NETHER_GOLD_ORE);
    }

    private static Potion fireResistance(ItemStack s) {
        if (s.getItem() != Items.POTION && s.getItem() != Items.SPLASH_POTION) return null;
        Potion p = PotionUtils.getPotion(s);
        return p == Potions.FIRE_RESISTANCE || p == Potions.LONG_FIRE_RESISTANCE ? p : null;
    }

    private void drinkFireResistance() {
        if (hasEffect(Effects.FIRE_RESISTANCE) || !(isOnFire() || isInLava() || doing.contains("blaze"))) return;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            Potion p = fireResistance(inv.getItem(i));
            if (p == null) continue;
            addEffect(new EffectInstance(Effects.FIRE_RESISTANCE, p == Potions.LONG_FIRE_RESISTANCE ? 9600 : 3600));
            inv.removeItemNoUpdate(i);
            swing(Hand.MAIN_HAND);
            return;
        }
    }

    /** Abre baús de estruturas ainda intactos (nunca os que players encheram). */
    private boolean loot(ServerWorld world) {
        if (chest == null) {
            if (tickCount % 40 != 0) return false;
            ChunkPos here = new ChunkPos(blockPosition());
            for (int x = -2; x <= 2; x++)
                for (int z = -2; z <= 2; z++)
                    for (Map.Entry<BlockPos, TileEntity> e : world.getChunk(here.x + x, here.z + z).getBlockEntities().entrySet()) {
                        BlockPos p = e.getKey();
                        if (e.getValue() instanceof LockableLootTileEntity && !looted.contains(p)
                                && Math.abs(p.getY() - getY()) < 16
                                && e.getValue().save(new CompoundNBT()).contains("LootTable")
                                && (chest == null || p.distSqr(blockPosition()) < chest.distSqr(blockPosition())))
                            chest = p.immutable();
                    }
            chestTicks = 0;
            return chest != null;
        }
        TileEntity te = world.getBlockEntity(chest);
        if (!(te instanceof LockableLootTileEntity) || ++chestTicks > 900) {
            looted.add(chest);
            chest = null;
            return false;
        }
        doing = "saqueando um baú";
        if (!atStation(chest)) return true;
        LockableLootTileEntity box = (LockableLootTileEntity) te;
        swing(Hand.MAIN_HAND);
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack stack = box.getItem(i);
            if (!stack.isEmpty() && stack.getItem() != Items.ROTTEN_FLESH && stack.getItem() != Items.SPIDER_EYE)
                give(box.removeItemNoUpdate(i));
        }
        box.setChanged();
        if (world.getBlockState(chest).getBlock() == Blocks.CHEST && te.save(new CompoundNBT()).contains("Items"))
            angerPiglins(world); // piglins não gostam que mexam nos baús
        looted.add(chest);
        chest = null;
        return true;
    }

    private void attractMonsters(ServerWorld world) {
        for (MobEntity m : world.getEntitiesOfClass(MobEntity.class, getBoundingBox().inflate(16))) {
            if (m instanceof IMob && !(m instanceof EndermanEntity) && !(m instanceof ZombifiedPiglinEntity)
                    && !(m instanceof EnderDragonEntity) && m.getTarget() == null && m.canSee(this)) {
                if (!(m instanceof PiglinEntity)) m.setTarget(this);
                else if (getItemBySlot(EquipmentSlotType.HEAD).getItem() != Items.GOLDEN_HELMET)
                    ((PiglinEntity) m).getBrain().setMemoryWithExpiry(MemoryModuleType.ANGRY_AT, getUUID(), 600L);
            }
        }
    }

    private boolean fightMonsters(ServerWorld world) {
        MobEntity threat = null;
        double best = 144;
        for (MobEntity m : world.getEntitiesOfClass(MobEntity.class, getBoundingBox().inflate(12))) {
            if (m instanceof IMob && m.isAlive() && (m.getTarget() == this || m == getLastHurtByMob()) && distanceToSqr(m) < best && canSee(m)) {
                threat = m;
                best = distanceToSqr(m);
            }
        }
        if (threat == null) return false;
        stopDigging();
        path.clear();
        doing = "se defendendo";
        boolean swelling = threat instanceof CreeperEntity && ((CreeperEntity) threat).getSwellDir() > 0;
        boolean ranged = threat instanceof AbstractSkeletonEntity || threat instanceof BlazeEntity
                || threat instanceof GhastEntity;
        if (swelling || ranged && distanceToSqr(threat) > 9) {
            if (raiseShield(threat)) {
                if (swelling) getNavigation().stop();
                else getNavigation().moveTo(threat, 0.7);
                return true;
            }
        }
        if (isUsingItem()) stopUsingItem();
        if (getHealth() < 6 || swelling) {
            flee(threat);
            return true;
        }
        boolean hit = threat instanceof BlazeEntity || threat instanceof GhastEntity ? attack(threat) : boatFight(threat);
        if (hit && !threat.isAlive() && threat instanceof BlazeEntity)
            give(new ItemStack(Items.BLAZE_ROD));
        return true;
    }

    /** Foge correndo e pulando. */
    private void flee(Entity from) {
        running = true;
        if (fleeTo == null || tickCount % 80 == 0 || blockPosition().distSqr(fleeTo) < 16) {
            Vector3d dir = position().subtract(from.position()).normalize();
            int x = (int) (getX() + dir.x * 24 + random.nextInt(9) - 4), z = (int) (getZ() + dir.z * 24 + random.nextInt(9) - 4);
            fleeTo = new BlockPos(x, level.dimension() == World.OVERWORLD ? surface(x, z) : blockPosition().getY(), z);
        }
        moveToward(fleeTo, 3);
    }

    private boolean raiseShield(Entity from) {
        if (getOffhandItem().getItem() != Items.SHIELD) return false;
        float yaw = (float) Math.toDegrees(Math.atan2(from.getZ() - getZ(), from.getX() - getX())) - 90;
        yRot = yHeadRot = yBodyRot = yaw;
        getLookControl().setLookAt(from, 90, 90);
        if (!isUsingItem()) startUsingItem(Hand.OFF_HAND);
        return true;
    }

    // chamados pelo jogo quando o dano acerta o escudo ou a armadura
    protected void hurtCurrentlyUsedShield(float damage) {
        if (damage >= 3 && useItem.getItem() == Items.SHIELD)
            getOffhandItem().hurtAndBreak(1 + (int) damage, this, e -> e.broadcastBreakEvent(Hand.OFF_HAND));
    }

    protected void hurtArmor(DamageSource source, float damage) {
        for (EquipmentSlotType slot : EquipmentSlotType.values())
            if (slot.getType() == EquipmentSlotType.Group.ARMOR)
                getItemBySlot(slot).hurtAndBreak(Math.max(1, (int) (damage / 4)), this, e -> e.broadcastBreakEvent(slot));
    }

    private void wear(int amount) {
        getMainHandItem().hurtAndBreak(amount, this, e -> e.broadcastBreakEvent(Hand.MAIN_HAND));
    }

    private void hunger() {
        double moved = position().distanceTo(lastMeal);
        lastMeal = position();
        if (moved < 2) exhaustion += (float) moved * 0.05F;
        exhaustion += 0.001F;
        while (exhaustion >= 4) {
            exhaustion -= 4;
            if (saturation > 0) saturation = Math.max(0, saturation - 1);
            else food = Math.max(0, food - 1);
        }
        if (tickCount % 80 != 0) return;
        if (food >= 18 && getHealth() < getMaxHealth()) {
            heal(1);
            exhaustion += 6;
        } else if (food == 0 && getHealth() > 1) {
            hurt(DamageSource.STARVE, 1);
        }
    }

    private static boolean edible(ItemStack s) {
        return s.getItem().getFoodProperties() != null && s.getItem() != Items.ROTTEN_FLESH
                && s.getItem() != Items.SPIDER_EYE;
    }

    private int foodStock() {
        int n = 0;
        for (int i = 0; i < inv.getContainerSize(); i++)
            if (edible(inv.getItem(i))) n += inv.getItem(i).getCount();
        return n;
    }

    private boolean eat() {
        if (food > 14 && !(getHealth() < 14 && food < 20)) return false;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack meal = inv.getItem(i);
            if (!edible(meal)) continue;
            // com fornalha e combustível, assa antes de comer (se não for urgente)
            if (food > 6 && Arrays.asList(SMELTABLE).contains(meal.getItem()) && fuel() != null
                    && owns(Items.FURNACE, furnacePos)) continue;
            doing = "comendo";
            stopDigging();
            if (++eatTicks % 4 == 0) swing(Hand.MAIN_HAND);
            if (eatTicks >= 32) {
                int points = meal.getItem().getFoodProperties().getNutrition();
                food = Math.min(20, food + points);
                saturation = Math.min(food, saturation + points * meal.getItem().getFoodProperties().getSaturationModifier() * 2);
                meal.shrink(1);
                eatTicks = 0;
            }
            return true;
        }
        return false;
    }

    /** Mantém um estoque de comida caçando animais. */
    private boolean forage(ServerWorld world) {
        if (foodStock() >= 6 || world.dimension() == World.END) return false;
        boolean urgent = foodStock() == 0 && food < 12;
        List<AnimalEntity> animals = world.getEntitiesOfClass(AnimalEntity.class,
                getBoundingBox().inflate(urgent ? 64 : 16), a -> a.isAlive() && !a.isBaby() && canSee(a));
        animals.sort(Comparator.comparingDouble(this::distanceToSqr));
        if (animals.isEmpty()) {
            if (!urgent || world.dimension() != World.OVERWORLD) return false;
            doing = "procurando comida";
            explore();
            return true;
        }
        doing = "caçando comida";
        AnimalEntity a = animals.get(0);
        if (distanceToSqr(a) > 100) moveToward(a.blockPosition(), 2);
        else attack(a);
        return true;
    }

    private boolean attack(LivingEntity t) {
        stopDigging();
        hold(Items.DIAMOND_SWORD, Items.IRON_SWORD, Items.STONE_SWORD);
        getLookControl().setLookAt(t, 30, 30);
        if (distanceToSqr(t) > 9 || !canSee(t)) {
            if (tickCount % 10 == 0) getNavigation().moveTo(t, 1.25);
            return false;
        }
        if (tickCount % 12 != 0) return false;
        swing(Hand.MAIN_HAND);
        boolean hit = doHurtTarget(t);
        if (hit) {
            wear(getMainHandItem().getItem() instanceof SwordItem ? 1 : 2);
            exhaustion += 0.1F;
        }
        return hit;
    }

    // ---------------- Fortaleza subterrânea e The End ----------------

    private void stronghold(ServerWorld world) {
        while (has(Items.BLAZE_ROD) && count(Items.BLAZE_POWDER) + count(Items.ENDER_EYE) < 12)
            make(Items.BLAZE_POWDER, 2, Items.BLAZE_ROD, 1);
        while (make(Items.ENDER_EYE, 1, Items.BLAZE_POWDER, 1, Items.ENDER_PEARL, 1)) { }

        doing = "indo para o stronghold";
        if (goal == null) goal = world.findNearestMapFeature(Structure.STRONGHOLD, blockPosition(), 100, false);
        if (goal == null) return;
        if (frames.size() < 12) {
            if (distanceToSqr(goal.getX(), getY(), goal.getZ()) > 400) {
                moveToward(new BlockPos(goal.getX(), surface(goal.getX(), goal.getZ()), goal.getZ()), 3);
            } else {
                scanFrames(world);
            }
            return;
        }
        int x = 0, y = 0, z = 0;
        for (BlockPos p : frames) { x += p.getX(); y += p.getY(); z += p.getZ(); }
        BlockPos center = new BlockPos(Math.round(x / 12F), y / 12, Math.round(z / 12F));
        doing = "indo para a sala do portal";
        if (distanceToSqr(Vector3d.atCenterOf(center)) > 16) {
            moveToward(center.above(), 3);
            return;
        }
        for (BlockPos p : frames) {
            BlockState s = world.getBlockState(p);
            if (s.getBlock() == Blocks.END_PORTAL_FRAME && !s.getValue(EndPortalFrameBlock.HAS_EYE)) {
                world.setBlockAndUpdate(p, s.setValue(EndPortalFrameBlock.HAS_EYE, true));
                inv.removeItemType(Items.ENDER_EYE, 1);
            }
        }
        for (int i = -1; i <= 1; i++)
            for (int j = -1; j <= 1; j++)
                world.setBlock(center.offset(i, 0, j), Blocks.END_PORTAL.defaultBlockState(), 2);
        announce("Portal do End aberto!");
        travelDimension(World.END);
    }

    /** Procura a sala do portal, um chunk por tick. */
    private void scanFrames(ServerWorld world) {
        doing = "procurando a sala do portal";
        int side = 17;
        if (scanIndex == 0) frames.clear();
        if (scanIndex >= side * side) {
            scanIndex = 0;
            return;
        }
        int cx = (goal.getX() >> 4) + scanIndex % side - 8, cz = (goal.getZ() >> 4) + scanIndex / side - 8;
        scanIndex++;
        world.getChunk(cx, cz);
        for (BlockPos p : BlockPos.betweenClosed(cx * 16, 5, cz * 16, cx * 16 + 15, 70, cz * 16 + 15))
            if (world.getBlockState(p).getBlock() == Blocks.END_PORTAL_FRAME) frames.add(p.immutable());
    }

    private void theEnd(ServerWorld world) {
        if (endTicks++ == 0) {
            teleportTo(30, surface(30, 0), 0);
            return;
        }
        ChunkPos center = new ChunkPos(0, 0);
        world.getChunkSource().addRegionTicket(TICKET, center, 8, center);
        if (endTicks < 100) return; // espera os chunks carregarem
        List<EnderCrystalEntity> crystals = world.getEntitiesOfClass(EnderCrystalEntity.class,
                getBoundingBox().inflate(128, 200, 128));
        if (!crystals.isEmpty()) {
            crystals.sort(Comparator.comparingDouble(this::distanceToSqr));
            breakCrystal(crystals.get(0));
            return;
        }
        perch = null;
        List<EnderDragonEntity> dragons = world.getDragons();
        if (dragons.isEmpty()) {
            doing = "esperando o dragão";
            if (endTicks > 200 && endTicks % 200 == 0 && world.players().isEmpty()) {
                EnderDragonEntity d = EntityType.ENDER_DRAGON.create(world);
                d.getPhaseManager().setPhase(PhaseType.HOLDING_PATTERN);
                d.moveTo(0, 128, 0, 0, 0);
                world.addFreshEntity(d);
            }
            return;
        }
        doing = "atacando o Ender Dragon";
        EnderDragonEntity dragon = dragons.get(0);
        float damage = 0;
        boolean close = getEyePosition(1).distanceTo(dragon.head.position()) < 5;
        if (close) {
            hold(Items.DIAMOND_SWORD, Items.IRON_SWORD, Items.STONE_SWORD);
            if (tickCount % 12 == 0) {
                swing(Hand.MAIN_HAND);
                wear(1);
                damage = 8;
            }
        } else if (hasAmmo() && canSee(dragon)) {
            if (tickCount % 30 == 0) {
                shoot(dragon);
                damage = 6;
            }
        } else if (dragon.getY() < 80) {
            moveToward(dragon.blockPosition(), 4);
        }
        if (damage > 0) {
            // o jogo ignora dano de mobs no dragão, então ele é repassado como explosão
            dragon.hurt(dragon.head, DamageSource.explosion(this), damage);
            if (dragon.getHealth() <= 1) {
                finished = true;
                doing = "zerou o jogo";
                announce("GG! Zerei o jogo. Os caçadores perderam.");
            }
        }
    }

    private boolean hasAmmo() {
        return has(Items.BOW) && inv.countItem(Items.ARROW) > 0 || inv.countItem(Items.SNOWBALL) > 0;
    }

    /** Primeiro tenta flecha ou bola de neve; se não der, faz torre e bate no cristal. */
    private void breakCrystal(EnderCrystalEntity c) {
        if (hasAmmo() && crystalShots < 5 && canSee(c)) {
            doing = "atirando nos cristais";
            if (tickCount % 30 == 0) {
                shoot(c);
                crystalShots++;
            }
            return;
        }
        doing = "subindo até um cristal";
        BlockPos at = c.blockPosition();
        if (getEyePosition(1).distanceTo(c.position().add(0, 0.5, 0)) <= 4.5 && canSee(c)) {
            hold(Items.DIAMOND_SWORD, Items.IRON_SWORD, Items.STONE_SWORD);
            swing(Hand.MAIN_HAND);
            wear(1);
            c.hurt(DamageSource.mobAttack(this), 1);
            perch = null;
            crystalShots = 0;
            return;
        }
        if (perch != null && (Math.abs(perch.getX() - at.getX()) > 9 || Math.abs(perch.getZ() - at.getZ()) > 9))
            perch = null;
        if (perch == null) {
            BlockPos base = new BlockPos(at.getX() + 7, surface(at.getX() + 7, at.getZ()), at.getZ());
            if (distanceToSqr(base.getX() + 0.5, getY(), base.getZ() + 0.5) > 4) moveToward(base, 1);
            else if (isOnGround()) perch = blockPosition();
            return;
        }
        if (getY() >= at.getY() - 0.5) moveToward(at, 3);
        else if (buildingItem() == null) gather("juntando blocos", b -> b.getBlock() == Blocks.END_STONE);
        else pillarUp(perch);
    }

    private void pillarUp(BlockPos base) {
        double dx = base.getX() + 0.5 - getX(), dz = base.getZ() + 0.5 - getZ();
        if (dx * dx + dz * dz > 0.15) {
            getMoveControl().setWantedPosition(base.getX() + 0.5, getY(), base.getZ() + 0.5, 0.6);
            return;
        }
        BlockPos p = base;
        while (p.getY() < 250 && !level.getBlockState(p).getMaterial().isReplaceable()) p = p.above();
        if (isOnGround()) getJumpControl().jump();
        else if (getY() > p.getY() + 0.95) placeBlock(p);
    }

    private void shoot(Entity t) {
        Item ammo = has(Items.BOW) && inv.countItem(Items.ARROW) > 0 ? Items.ARROW : Items.SNOWBALL;
        hold(ammo == Items.ARROW ? Items.BOW : Items.SNOWBALL);
        getLookControl().setLookAt(t, 90, 90);
        swing(Hand.MAIN_HAND);
        double dx = t.getX() - getX(), dz = t.getZ() - getZ();
        double dy = t.getY() - getEyeY() + Math.sqrt(dx * dx + dz * dz) * 0.1;
        if (ammo == Items.ARROW) {
            ArrowEntity arrow = new ArrowEntity(level, this);
            arrow.shoot(dx, dy, dz, 3.0F, 0.5F);
            level.addFreshEntity(arrow);
            inv.removeItemType(Items.ARROW, 1);
            wear(1);
        } else {
            SnowballEntity ball = new SnowballEntity(level, this);
            ball.shoot(dx, dy, dz, 2.0F, 0.5F);
            level.addFreshEntity(ball);
            if (getMainHandItem().getItem() == Items.SNOWBALL) getMainHandItem().shrink(1);
        }
    }

    // ---------------- estratégia ----------------

    private int blocks() {
        int n = 0;
        for (Item i : BUILDING) n += inv.countItem(i);
        return n;
    }

    private int buckets() {
        return count(Items.BUCKET) + count(Items.WATER_BUCKET) + count(Items.LAVA_BUCKET);
    }

    private void swap(Item from, Item to) {
        if (getMainHandItem().getItem() == from) setItemSlot(EquipmentSlotType.MAINHAND, new ItemStack(to));
        else if (!inv.removeItemType(from, 1).isEmpty()) give(new ItemStack(to));
    }

    /** No começo, se afasta mais de 100 blocos do spawn dos caçadores. */
    private void escapeSpawn(ServerWorld world) {
        BlockPos spawn = world.getSharedSpawnPos();
        double dx = getX() - spawn.getX(), dz = getZ() - spawn.getZ();
        if (dx * dx + dz * dz > 120 * 120 || tickCount > 3600) {
            escaped = true;
            return;
        }
        doing = "se afastando do spawn";
        if (escapeTo == null || tickCount % 900 == 0) {
            double a = random.nextDouble() * Math.PI * 2;
            int x = (int) (spawn.getX() + Math.cos(a) * 140), z = (int) (spawn.getZ() + Math.sin(a) * 140);
            escapeTo = new BlockPos(x, surface(x, z), z);
        }
        running = true;
        moveToward(escapeTo, 3);
    }

    /** Vila: golem pelo truque de subir 3 blocos e feno para pão. */
    private boolean village(ServerWorld world) {
        if (world.dimension() != World.OVERWORLD) return false;
        if (villagePos == null) {
            villagePos = world.findNearestMapFeature(Structure.VILLAGE, blockPosition(), 30, false);
            if (villagePos == null || distanceToSqr(villagePos.getX(), getY(), villagePos.getZ()) > 350 * 350) {
                villageDone = true;
                return false;
            }
        }
        if (++villageTicks > 6000) {
            villageDone = true;
            return false;
        }
        if (distanceToSqr(villagePos.getX(), getY(), villagePos.getZ()) > 48 * 48) {
            doing = "indo até a vila";
            moveToward(new BlockPos(villagePos.getX(), surface(villagePos.getX(), villagePos.getZ()), villagePos.getZ()), 4);
            return true;
        }
        List<ItemEntity> loot = world.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(12),
                i -> i.getItem().getItem() == Items.IRON_INGOT);
        if (!loot.isEmpty()) {
            perch = null;
            moveToward(loot.get(0).blockPosition(), 1);
            return true;
        }
        List<IronGolemEntity> golems = world.getEntitiesOfClass(IronGolemEntity.class, getBoundingBox().inflate(32),
                Entity::isAlive);
        if (!golems.isEmpty() && count(Items.IRON_INGOT) + smelting < ironNeeded() && (perch != null || blocks() >= 3)) {
            golemTrick(golems.get(0));
            return true;
        }
        perch = null;
        if (count(Items.HAY_BLOCK) * 9 + count(Items.WHEAT) + foodStock() * 3 < 18) {
            if (mineTarget != null || tickCount % 40 != 0 || findBlock(b -> b.getBlock() == Blocks.HAY_BLOCK) != null) {
                gather("pegando feno", b -> b.getBlock() == Blocks.HAY_BLOCK);
                return true;
            }
        }
        villageDone = true;
        return false;
    }

    private void golemTrick(IronGolemEntity golem) {
        doing = "matando o golem de cima de 3 blocos";
        if (perch == null) {
            if (distanceToSqr(golem) > 100) moveToward(golem.blockPosition(), 6);
            else if (isOnGround()) perch = blockPosition();
            return;
        }
        golem.setTarget(this);
        if (level.getBlockState(perch.above(2)).getMaterial().isReplaceable()) {
            if (buildingItem() == null) perch = null;
            else pillarUp(perch);
            return;
        }
        hold(Items.DIAMOND_SWORD, Items.IRON_SWORD, Items.STONE_SWORD);
        getLookControl().setLookAt(golem, 90, 90);
        if (tickCount % 12 == 0 && getEyePosition(1).distanceTo(golem.position().add(0, 2.2, 0)) <= 4) {
            swing(Hand.MAIN_HAND);
            if (doHurtTarget(golem)) wear(1);
        }
    }

    // ---------------- portal ----------------

    private void portalStrategy(ServerWorld world) {
        if (casting) {
            castPortal(world);
        } else if (portalBase == null && count(Items.OBSIDIAN) >= 14) {
            buildPortal(world);
        } else if (!has(Items.WATER_BUCKET)) {
            getObsidian(world); // primeiro enche o balde
        } else if (lavaSearch < 3600 && portalBase == null) {
            doing = "procurando poça de lava na superfície";
            lavaSearch++;
            if (pool == null && tickCount % 40 == 0)
                pool = findBlock(b -> b.getFluidState().is(FluidTags.LAVA) && b.getFluidState().isSource(),
                        p -> p.getY() >= 55 && level.isEmptyBlock(p.above()));
            if (pool == null) explore();
            else if (inv.countItem(Items.BUCKET) > 0) casting = true;
            else if (!make(Items.BUCKET, 1, Items.IRON_INGOT, 3))
                gather("ferro para o segundo balde", b -> b.getBlock() == Blocks.IRON_ORE);
        } else if (!has(Items.DIAMOND_PICKAXE)) {
            if (count(Items.DIAMOND) < 3) gather("procurando diamantes", b -> b.getBlock() == Blocks.DIAMOND_ORE);
            else gather("pegando madeira", b -> b.is(BlockTags.LOGS));
        } else {
            getObsidian(world);
        }
    }

    private void stopCasting() {
        casting = false;
        lavaSearch = 3600;
        pool = lavaTarget = null;
    }

    /** Técnica de speedrunner: leva lava no balde até a moldura e joga água. */
    private void castPortal(ServerWorld world) {
        if (portalBase == null) {
            doing = "escolhendo lugar para o portal";
            for (int d = 3; d <= 7 && portalBase == null; d++)
                for (Direction dir : Direction.Plane.HORIZONTAL) {
                    BlockPos c = pool.relative(dir, d).above(), stand = c.offset(0, 0, 2);
                    if (Pathfinder.floor(world, stand.below()) && world.getFluidState(stand.below()).isEmpty()
                            && Pathfinder.open(world, stand) && world.getFluidState(c.below()).isEmpty()) {
                        portalBase = c;
                        break;
                    }
                }
            if (portalBase == null) stopCasting();
            return;
        }
        List<BlockPos> missing = missingFrame();
        if (missing.isEmpty()) {
            buildPortal(world);
            casting = false;
            return;
        }
        if (waterPos != null) return;
        doing = "criando o portal com balde (" + (14 - missing.size()) + "/14)";
        if (has(Items.LAVA_BUCKET)) {
            BlockPos stand = portalBase.offset(0, 0, 2), p = missing.get(0);
            if (blockPosition().distSqr(stand) > 2) moveToward(stand, 0.5);
            else if (!world.getBlockState(p).getMaterial().isReplaceable()) mine(p);
            else if (inReach(p)) {
                hold(Items.LAVA_BUCKET);
                pourWater(world, p);
                swap(Items.LAVA_BUCKET, Items.BUCKET);
            }
            return;
        }
        if (lavaTarget != null && !world.getFluidState(lavaTarget).is(FluidTags.LAVA)) lavaTarget = null;
        if (lavaTarget == null) {
            if (tickCount % 20 != 0) return;
            lavaTarget = findBlock(b -> b.getFluidState().is(FluidTags.LAVA) && b.getFluidState().isSource(),
                    p -> level.isEmptyBlock(p.above()));
            if (lavaTarget == null) {
                stopCasting(); // a lava acabou: usa o método dos diamantes
                return;
            }
        }
        if (inReach(lavaTarget) && canSeeBlock(lavaTarget, RayTraceContext.FluidMode.SOURCE_ONLY)) {
            swing(Hand.MAIN_HAND);
            world.setBlockAndUpdate(lavaTarget, Blocks.AIR.defaultBlockState());
            swap(Items.BUCKET, Items.LAVA_BUCKET);
            lavaTarget = null;
        } else moveToward(lavaTarget.above(), 2);
    }

    // ---------------- caçadores ----------------

    private boolean isHunter(PlayerEntity p) {
        for (int i = 0; i < p.inventory.getContainerSize(); i++) {
            ItemStack s = p.inventory.getItem(i);
            if (s.getItem() == Items.COMPASS && s.getTag() != null && s.getTag().getBoolean("SpeedrunnerCompass"))
                return true;
        }
        return false;
    }

    private void updateCompasses() {
        for (ServerPlayerEntity p : getServer().getPlayerList().getPlayers()) {
            boolean found = false;
            for (int i = 0; i < p.inventory.getContainerSize(); i++) {
                ItemStack s = p.inventory.getItem(i);
                if (s.getItem() != Items.COMPASS || s.getTag() == null
                        || !s.getTag().getBoolean("SpeedrunnerCompass")) continue;
                found = true;
                s.getTag().put("LodestonePos", NBTUtil.writeBlockPos(blockPosition()));
                s.getTag().putString("LodestoneDimension", level.dimension().location().toString());
                s.getTag().putBoolean("LodestoneTracked", false);
            }
            if (found && !hunted) {
                hunted = true;
                announce("Então tem caçador na área... vou me preparar.");
            }
            if (found && p.getMainHandItem().getItem() == Items.COMPASS) {
                String info = p.level == level ? (int) p.distanceTo(this) + " blocos"
                        : "está em " + level.dimension().location().getPath();
                p.displayClientMessage(new StringTextComponent("Speedrunner: " + info), true);
            }
        }
    }

    private float weapon(List<ItemStack> items) {
        float best = 1;
        for (ItemStack s : items) {
            if (s.getItem() instanceof SwordItem) best = Math.max(best, 1 + ((SwordItem) s.getItem()).getDamage());
            if (s.getItem() instanceof AxeItem) best = Math.max(best, 1 + ((AxeItem) s.getItem()).getAttackDamage());
        }
        return best;
    }

    private static double taken(float damage, LivingEntity victim) {
        return damage * (1 - Math.min(20, victim.getArmorValue()) * 0.04);
    }

    /** Compara armas, armaduras e vida: verdadeiro se a IA provavelmente perderia. */
    private boolean outmatched(List<PlayerEntity> hunters) {
        List<ItemStack> mine = new ArrayList<>();
        for (int i = 0; i < inv.getContainerSize(); i++) mine.add(inv.getItem(i));
        mine.add(getMainHandItem());
        float myWeapon = weapon(mine);
        double myHits = 0, damageToMe = 0;
        for (PlayerEntity p : hunters) {
            List<ItemStack> theirs = new ArrayList<>(p.inventory.items);
            theirs.addAll(p.inventory.offhand);
            myHits += p.getHealth() / taken(myWeapon, p);
            damageToMe += taken(weapon(theirs), this);
        }
        return myHits > getHealth() / damageToMe * 1.3;
    }

    private boolean fightEnemy(ServerWorld world) {
        List<PlayerEntity> hunters = new ArrayList<>();
        PlayerEntity nearest = null;
        for (PlayerEntity p : world.players())
            if (p.isAlive() && !p.isCreative() && !p.isSpectator() && distanceToSqr(p) < 40 * 40 && isHunter(p)) {
                hunters.add(p);
                if (nearest == null || distanceToSqr(p) < distanceToSqr(nearest)) nearest = p;
            }
        if (nearest == null) {
            enemy = null;
            fleeTo = null;
            return false;
        }
        hunted = true;
        boolean engaged = enemy != null || distanceToSqr(nearest) < 36;
        boolean weak = outmatched(hunters);
        if (!weak && !engaged) return false;
        stopDigging();
        boolean cornered = distanceToSqr(nearest) < 12;
        if ((weak || getHealth() < 6) && !cornered) {
            doing = "fugindo de " + nearest.getName().getString();
            if (isUsingItem()) stopUsingItem();
            flee(nearest);
            return true;
        }
        doing = "lutando com " + nearest.getName().getString();
        if (distanceToSqr(nearest) > 12 && raiseShield(nearest)) getNavigation().moveTo(nearest, 0.8);
        else {
            if (isUsingItem()) stopUsingItem();
            attack(nearest);
        }
        return true;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        calmTicks = 0;
        eatTicks = 0;
        if (source.getEntity() instanceof PlayerEntity && isHunter((PlayerEntity) source.getEntity())) {
            hunted = true;
            enemy = source.getEntity().getUUID();
        }
        return super.hurt(source, amount);
    }

    @Override
    public void die(DamageSource source) {
        super.die(source);
        if (level.isClientSide) return;
        announce("Morri... os caçadores venceram.");
        for (int i = 0; i < inv.getContainerSize(); i++) spawnAtLocation(inv.removeItemNoUpdate(i));
        for (EquipmentSlotType s : EquipmentSlotType.values()) {
            spawnAtLocation(getItemBySlot(s).copy());
            setItemSlot(s, ItemStack.EMPTY);
        }
        current = null;
    }

    @Override
    protected void dropCustomDeathLoot(DamageSource source, int looting, boolean byPlayer) {
        // o die() já solta tudo
    }

    // ---------------- salvar ----------------

    @Override
    public void addAdditionalSaveData(CompoundNBT tag) {
        super.addAdditionalSaveData(tag);
        ListNBT list = new ListNBT();
        for (int i = 0; i < inv.getContainerSize(); i++)
            if (!inv.getItem(i).isEmpty()) list.add(inv.getItem(i).save(new CompoundNBT()));
        tag.put("Inv", list);
        if (portalPos != null) tag.putLong("Portal", portalPos.asLong());
        if (portalBase != null) tag.putLong("Base", portalBase.asLong());
        tag.putBoolean("Hunted", hunted);
        tag.putInt("Food", food);
        tag.putBoolean("Escaped", escaped);
        tag.putBoolean("VillageDone", villageDone);
        tag.putBoolean("BastionDone", bastionDone);
        if (spawner != null) tag.putLong("Spawner", spawner.asLong());
        tag.putFloat("Saturation", saturation);
        if (tablePos != null) tag.putLong("Table", tablePos.asLong());
        if (furnacePos != null) tag.putLong("Furnace", furnacePos.asLong());
        tag.putBoolean("Finished", finished);
    }

    @Override
    public void readAdditionalSaveData(CompoundNBT tag) {
        super.readAdditionalSaveData(tag);
        ListNBT list = tag.getList("Inv", 10);
        for (int i = 0; i < list.size(); i++) inv.addItem(ItemStack.of(list.getCompound(i)));
        if (tag.contains("Portal")) portalPos = BlockPos.of(tag.getLong("Portal"));
        if (tag.contains("Base")) portalBase = BlockPos.of(tag.getLong("Base"));
        hunted = tag.getBoolean("Hunted");
        if (tag.contains("Food")) food = tag.getInt("Food");
        escaped = tag.getBoolean("Escaped");
        villageDone = tag.getBoolean("VillageDone");
        bastionDone = tag.getBoolean("BastionDone");
        if (tag.contains("Spawner")) spawner = BlockPos.of(tag.getLong("Spawner"));
        saturation = tag.getFloat("Saturation");
        if (tag.contains("Table")) tablePos = BlockPos.of(tag.getLong("Table"));
        if (tag.contains("Furnace")) furnacePos = BlockPos.of(tag.getLong("Furnace"));
        finished = tag.getBoolean("Finished");
    }
}
