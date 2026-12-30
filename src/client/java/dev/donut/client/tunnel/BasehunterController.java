package dev.donut.client.tunnel;

import dev.donut.client.autobuild.AutoBuilderController;
import dev.donut.client.config.ClientConfig;
import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.fly.FlyController;
import dev.donut.client.freecam.FreecamController;
import dev.donut.client.spectrebuilder.BuilderPlacement;
import dev.donut.client.tunnel.StructureDetector.Hit;
import dev.donut.client.tunnel.StepDriver.Approach;
import dev.donut.client.tunnel.TunnelPlanner.Step;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** All world and input work runs on the client thread. Jobs are never deserialized. */
public final class BasehunterController {
    public enum Status { IDLE, RUNNING, WAITING, FOUND }
    private static final BasehunterController INSTANCE = new BasehunterController();
    public static BasehunterController get() { return INSTANCE; }

    private final StructureIndex index = new StructureIndex();
    private final RedstoneCheck redstone = new RedstoneCheck(ThreadLocalRandom.current());
    private final MiningDiagnostics diagnostics = new MiningDiagnostics();
    private final MiningExecutor miner = new MiningExecutor(diagnostics);
    private final HuntMap map = new HuntMap();
    private final TunnelNavigation navigation = new TunnelNavigation(map);
    private HuntMapStore maps;
    private final PositionRecovery recovery = new PositionRecovery();
    private final HostileEscape escape = new HostileEscape();
    private FootingRecovery footing;
    private ClientConfig config;
    private BasehunterSettings settings;
    private ClientLevel level;
    private LocalPlayer player;
    private StepDriver driver;
    private TunnelPlanner route;
    // A cleared crossing and the next cut may overlap. Only arriving at
    // crossing.to() advances feet and the distance shown in the HUD.
    private Step crossing, step, lastCrossing;
    private boolean rejoining;
    private CrawlEntry entry;
    private BlockPos feet;
    private BlockPos retriedShaftCut;
    private Hit hit;
    private Status status = Status.IDLE;
    private String reason = "";
    private String turnReason = "";
    private int completedLegs;
    private int delay, retries, moveTicks, waitTicks, breaks, recoveries;
    private int retryIn, settled, crawlCooldown, lastCorrectionTick;
    private String worldId;
    private net.minecraft.client.player.ClientInput normalInput;
    private boolean returning;
    private float health;

    private BasehunterController() {}
    public void install(ClientConfig config, Path mapDirectory) {
        this.config = config;
        maps = new HuntMapStore(mapDirectory, map);
    }
    public void shutdown() {
        cancel();
        maps.flush();
    }
    public HuntMap.View mapView() {
        return route == null || player == null ? null : map.view(player.blockPosition(), settings.radius);
    }
    public Direction direction() { return route.heading(); }
    public String turnReason() { return turnReason; }
    public BlockPos surveyCorner() {
        return route != null && settings.surveying() && map.leg() != null ? map.leg().end() : null;
    }
    public int surveyPass() { return surveyCorner() == null ? 0 : map.leg().number() + 1; }
    public void clearMap(Minecraft mc) {
        var id = worldId(mc);
        if (id == null || route != null && !id.equals(worldId)) return;
        maps.open(id, targetY());
        map.clear();
        maps.save();
        navigation.invalidate();
        turnReason = "";
        mc.player.displayClientMessage(Component.literal("Basehunter · Cleared map for Y " + targetY()), true);
    }
    public BasehunterSettings settings() { return config.basehunter; }
    public Status status() { return status; }
    public String reason() {
        if (controlling() && redstone.remaining() > 0 && !recovery.active() && !player.isInWater() && !player.isInLava())
            return "Checking redstone · " + redstone.remaining() + " ticks";
        return reason;
    }
    public Hit hit() { return hit; }
    public boolean running() { return controlling() || status == Status.WAITING; }
    public boolean controlling() { return status == Status.RUNNING; }
    public Vec3 cameraOffset(net.minecraft.world.entity.Entity camera) {
        return camera == player && controlling() && driver != null ? driver.cameraOffset(System.nanoTime()) : Vec3.ZERO;
    }
    public boolean holdingAttack() { return controlling() && miner.holdingAttack(); }
    public boolean resumable() { return status == Status.FOUND; }
    public int breaks() { return breaks; }
    public int recoveries() { return recoveries; }
    // Gravity can carry us down the shaft while we wait for a break confirmation.
    private BlockPos displayedFeet() {
        return player != null && inShaft(player.blockPosition()) ? player.blockPosition() : feet;
    }
    public int progress() { return route == null ? 0 : completedLegs + Math.max(0, route.progress(feet)); }
    public boolean crawling() { return player != null && player.hasPose(Pose.SWIMMING); }
    public int downwardStepsLeft() { return route == null ? 0 : Math.max(0, displayedFeet().getY() - route.targetY()); }
    public int upwardStepsLeft() { return route == null ? 0 : Math.max(0, route.targetY() - feet.getY()); }
    public double descentFraction() {
        if (route == null || route.descent() == 0) return 0;
        return 1 - (double)downwardStepsLeft() / route.descent();
    }
    public String heading() { return route == null ? "" : route.heading().getName().toUpperCase(Locale.ROOT); }
    public int targetY() { return route == null ? settings().targetY : route.targetY(); }

    private String depthIssue(Minecraft mc) {
        int y = targetY();
        if (y <= mc.level.getMinY() || y > mc.level.getMaxY() - 2)
            return "Y " + y + " leaves no room for a floor or roof here.";
        return null;
    }

    public String preview(Minecraft mc) {
        if (mc.player == null || mc.level == null) return "Join a Survival world to preview the route.";
        if (running() || resumable()) return heading() + " · Target Y " + targetY() + " · Last safe position " + feet.toShortString()
                + " · " + progress() + " level blocks. " + reason();
        var s = settings();
        String issue = depthIssue(mc);
        if (issue != null) return issue;
        int y = s.targetY;
        var plan = new TunnelPlanner(mc.player.blockPosition(), mc.player.getDirection(), y);
        var sample = plan.preview(plan.start());
        int solid = 0;
        for (var p : sample) {
            if (!mc.level.hasChunkAt(p)) return "Waiting for nearby terrain.";
            if (!mc.level.getBlockState(p).isAir()) solid++;
        }
        String vertical = plan.ascent() > 0 ? "Climb " + plan.ascent() + " blocks to Y " + y
                : plan.descent() == 0 ? "Level at Y " + y
                : plan.descent() + " blocks straight down to (" + plan.exit().toShortString() + ")";
        return plan.heading().getName().toUpperCase(Locale.ROOT) + " · " + vertical
                + ". A* routing · continuous search. "
                + solid + " of the next " + sample.size() + " blocks are solid. "
                + MiningTools.pickBudget(mc.player, s.reserve) + " pick uses · " + freeSlots(mc.player) + " free slots.";
    }

    private static int freeSlots(LocalPlayer player) {
        int slots = 0;
        for (int i = 0; i < 36; i++) if (player.getInventory().getItem(i).isEmpty()) slots++;
        return slots;
    }

    public void toggle(Minecraft mc) {
        if (running()) cancel();
        else start(mc);
    }

    public void start(Minecraft mc) {
        cancel();
        settings = settings();
        settings.sanitize();
        String issue = preflight(mc);
        if (issue != null && (mc.level == null || mc.player == null || mc.gameMode == null
                || !mc.player.isAlive() || depthIssue(mc) != null)) { notice(mc, issue); return; }
        var start = mc.player.blockPosition();
        diagnostics.startRun();
        route = new TunnelPlanner(start, mc.player.getDirection(), settings.targetY);
        level = mc.level;
        player = mc.player;
        worldId = worldId(mc);
        maps.open(worldId, route.targetY());
        completedLegs = 0;
        turnReason = "";
        feet = start;
        breaks = recoveries = crawlCooldown = 0;
        navigation.arrived(start);
        if (issue == null) acquire(mc);
        else {
            // Temporary conflicts can exist on the first toggle as well as mid-route.
            health = player.getHealth();
            status = Status.WAITING;
            reason = issue;
            settled = retryIn = 0;
        }
    }

    private String preflight(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.gameMode == null || !mc.player.isAlive())
            return "Join a world before starting.";
        if (!mc.isWindowActive()) return "Focus Minecraft to start.";
        if (mc.gameMode.getPlayerMode() != GameType.SURVIVAL) return "Switch to Survival mode.";
        if (!mc.player.onGround() || mc.player.isPassenger() || mc.player.isInWater() || mc.player.isInLava()
                || mc.player.isFallFlying() || mc.player.isCrouching()) return "Stand on dry, solid ground.";
        if (mc.player.isUsingItem()) return "Finish using the current item first.";
        if (conflict()) return "Disable conflicting movement, combat or builder modules.";
        return depthIssue(mc);
    }

    private boolean conflict() {
        return FreecamController.enabled() || FlyController.enabled() || BuilderPlacement.placing()
                || AutoBuilderController.get().isRunning() || config.aimAssist.enabled || config.triggerbot.enabled
                || config.anchorMacro.enabled || config.crystalAura.enabled || config.autoTotem.enabled;
    }

    private void acquire(Minecraft mc) {
        if (mc.gameMode.isDestroying()) mc.gameMode.stopDestroyBlock();
        normalInput = player.input;
        driver = new StepDriver(player, new HuntPace(settings, ThreadLocalRandom.current()));
        lastCorrectionTick = -1;
        navigation.invalidate();
        health = player.getHealth();
        delay = waitTicks = retries = moveTicks = 0;
        retriedShaftCut = null;
        hit = null;
        index.refresh();
        status = Status.RUNNING;
        reason = "Checking nearby terrain";
    }

    public void resume(Minecraft mc) {
        if (!resumable()) return;
        if (!sameSession(mc)) { cancel(); return; }
        String issue = preflight(mc);
        if (issue != null) { notice(mc, issue); return; }
        if (!player.blockPosition().equals(feet) && !inShaft(player.blockPosition())
                && !(crossing != null && player.blockPosition().equals(crossing.to()))
                && !(entry != null && entry.contains(player.blockPosition()))) {
            notice(mc, "Return to " + feet.toShortString() + " or cancel and start a new route."); return;
        }
        if (hit != null) index.dismiss(hit);
        acquire(mc);
    }

    private boolean sameSession(Minecraft mc) {
        return level != null && mc.level == level && mc.player == player && player.isAlive() && !player.isRemoved()
                && mc.gameMode != null && settings == settings();
    }
    private void release() {
        Minecraft mc = Minecraft.getInstance();
        diagnostics.release();
        escape.reset();
        footing = null;
        lastCrossing = null;
        rejoining = false;
        recovery.clear();
        navigation.invalidate();
        miner.releaseAttack(mc);
        if (mc.level == level && mc.player == player) miner.abort(mc);
        if (driver != null) driver.release(mc);
        driver = null;
    }
    public void yieldControl(String why) {
        defer(why, 5);
    }

    /** A wait is still an enabled job. Give control back while the obstacle persists. */
    private void defer(String why, int ticks) {
        if (!controlling()) return;
        release();
        status = Status.WAITING;
        retryIn = ticks;
        settled = 0;
        reason = why;
    }

    private static String worldId(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        String id = server != null ? "save:" + server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .toAbsolutePath().normalize() : mc.getCurrentServer() != null ? "server:" + mc.getCurrentServer().ip : null;
        return id == null || mc.level == null ? null : id + "/" + mc.level.dimension().identifier();
    }

    /** Never keep a client world, player, pending packet or borrowed input across a respawn.
     * Only a matching world in this client process can recover the route. */
    public void disconnected() {
        if (!running() || worldId == null) { cancel(); return; }
        maps.save();
        defer("Waiting for the same world", 20);
        miner.reset();
        navigation.reset();
        index.clear();
        redstone.clear();
        normalInput = null;
        level = null;
        player = null;
        entry = null;
        crossing = step = null;
        reason = "Waiting for the same world";
        returning = true;
        retryIn = 20;
        settled = 0;
    }

    private boolean attach(Minecraft mc) {
        if (mc.level == null || mc.player == null || mc.gameMode == null
                || !mc.player.isAlive() || mc.player.isRemoved()) return false;
        String current = worldId(mc);
        if (current == null) return false;
        if (!current.equals(worldId)) { cancel(); return false; }
        level = mc.level;
        player = mc.player;
        health = player.getHealth();
        // Never dig into an unrelated spawn point after a reconnect or death.
        reason = "Waiting to return to the tunnel";
        return true;
    }
    public void cancel() {
        if (route != null) maps.save();
        release();
        miner.reset();
        index.clear();
        redstone.clear();
        navigation.reset();
        entry = null;
        returning = false;
        crossing = step = null;
        route = null;
        feet = null;
        hit = null;
        status = Status.IDLE;
        worldId = null;
        normalInput = null;
        reason = "";
        level = null;
        player = null;
    }
    private void notice(Minecraft mc, String message) {
        reason = message;
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("Basehunter · " + message), false);
    }

    public void chunkChanged(int x, int z) {
        if (running()) index.invalidateChunk(x, z);
    }
    public void blockUpdated(BlockPos pos, BlockState state) {
        if (running()) {
            index.invalidate(pos);
            if (!pos.equals(miner.target())) navigation.changed(pos);
        }
        miner.blockUpdated(pos, state);
    }
    public void acknowledged(int sequence) {
        miner.acknowledged(sequence);
        if (entry != null) entry.acknowledged(sequence);
        if (footing != null) footing.acknowledged(sequence);
    }
    /** Vanilla has already applied and acknowledged the server's position. */
    public void corrected(Vec3 before) {
        if (!running()) return;
        var mc = Minecraft.getInstance();
        if (!controlling()) { settled = 0; return; }
        if (!sameSession(mc)) { disconnected(); return; }
        diagnostics.correction();
        if (before == null || !BlockPos.containing(before).equals(player.blockPosition())) diagnostics.relocated();
        if (!recovery.active() && before != null && !player.isInWater() && !player.isInLava()
                && level.noCollision(player, player.getBoundingBox().deflate(.001)) && onRoute(mc, before)) {
            if (footing != null) diagnostics.footingCorrection(true);
            driver.steady(before);
            // Several corrections can arrive before the next movement tick.
            // Apply each position, but count the burst as a single recovery.
            if (lastCorrectionTick != player.tickCount) recoveries++;
            lastCorrectionTick = player.tickCount;
            return;
        }
        driver.corrected();
        if (footing != null) diagnostics.footingCorrection(false);
        footing = null;
        escape.reset();
        lastCrossing = null;
        rejoining = false;
        navigation.invalidate();
        miner.abort(mc); // Retain a pending finished cut until its own confirmation arrives.
        if (!recovery.begin(before, player.position())) {
            defer("Large position change · checking landing", 12);
            return;
        }
        crossing = step = null;
        if (entry != null && entry.unplaced()) entry = null;
        delay = retries = moveTicks = waitTicks = 0;
        reason = "Position adjusted · checking footing";
    }

    /** A correction inside the passage may arrive while walking, changing
     * tools, or awaiting confirmation. The current route still applies. */
    private boolean onRoute(Minecraft mc, Vec3 before) {
        BlockPos here = player.blockPosition();
        double shift = player.position().distanceToSqr(before);
        // A side step above target Y is still a crossing. Treating it as a
        // vertical shaft would send the player back to the unsafe center.
        if (footing != null) {
            if (shift > .25 || Math.abs(player.getY() - before.y) > .04
                    || !footing.onPath(mc, settings, BlockPos.containing(before))) return false;
            return !miner.holdingAttack() || miner.target().equals(footing.cut()) && miner.aim(driver) != null;
        }
        if (feet.getY() > route.targetY()) {
            if (miner.holdingAttack()) {
                if (!miner.sameShaftCut(mc, driver, level.getBlockState(miner.target()))
                        || miner.aim(driver) == null) return false;
                feet = here;
                return true;
            }
            return shift <= .25 && inShaft(here);
        }
        if (!here.equals(feet) && (crossing == null || !here.equals(crossing.to()))) {
            if (shift > .25 || Math.abs(player.getY() - before.y) > .04
                    || !BlockPos.containing(before).equals(feet) || !canRejoin(here)
                    || miner.holdingAttack() && miner.aim(driver) == null) return false;
            rejoining = true;
            moveTicks = 0;
            return true;
        }
        if (miner.holdingAttack()) {
            return (here.equals(BlockPos.containing(before)) || crossing != null && shift <= .25
                    && (here.equals(feet) || here.equals(crossing.to())))
                    && shift <= 1
                    && Math.abs(player.getY() - before.y) < .05 && miner.aim(driver) != null;
        }
        if (entry != null || shift > .25 || Math.abs(player.getY() - before.y) > .04) return false;
        return SafetyChecks.floor(level, here.below()) == null
                && (step == null || SafetyChecks.inspect(level, step) == null);
    }

    /** A small rollback can put us just behind a boundary we already crossed.
     * Revalidate that exact passage before walking the rest of it again. */
    private boolean canRejoin(BlockPos here) {
        if (entry != null || lastCrossing == null || !lastCrossing.from().equals(here)
                || !lastCrossing.to().equals(feet) || !here.relative(route.heading()).equals(feet)
                || lastCrossing.crawl() != crawling()
                || SafetyChecks.floor(level, here.below()) != null
                || crawling() && !SafetyChecks.roof(level, here.above())
                || SafetyChecks.inspect(level, lastCrossing) != null || firstCut(lastCrossing) != null
                || obstructed(lastCrossing)) return false;
        return (crossing == null || crossing.to().equals(feet.relative(route.heading())))
                && (step == null || step.to().equals(step.from().relative(route.heading()))
                && SafetyChecks.inspect(level, step) == null);
    }

    private void recover(Minecraft mc, BlockPos here) {
        var state = recovery.settle(player.position(), player.onGround(), player.getDeltaMovement().horizontalDistanceSqr());
        if (state == PositionRecovery.State.WAIT) return;
        if (state == PositionRecovery.State.UNSAFE) {
            defer("Waiting for stable ground", 10);
            return;
        }
        if (!level.noCollision(player, player.getBoundingBox().deflate(.001))) {
            defer("Waiting for clear space", 10);
            return;
        }
        if (here.getY() == route.targetY()) {
            var floor = SafetyChecks.floor(level, here.below());
            if (floor != null && floor.risk() != SafetyChecks.Risk.DROP) { defer(floor.message(), 10); return; }
        }
        if (entry != null && (!entry.reconcile(here) || entry.risk(mc) != null)) {
            abandonCrawl("Rechecking crawl entrance");
            return;
        }
        recovery.clear();
        feet = here;
        navigation.arrived(here);
        recoveries++;
        reason = "Position adjusted · replanning";
    }

    private String interruption(Minecraft mc) {
        if (mc.screen != null || mc.isPaused() || !mc.isWindowActive()) return "Menu open or focus lost";
        if (conflict() || mc.getCameraEntity() != player || mc.gameMode.getPlayerMode() != GameType.SURVIVAL)
            return "Waiting for Survival controls";
        if (controlling() ? player.input != driver : normalInput != null && player.input != normalInput)
            return "Waiting for movement controls";
        if (player.isUsingItem() || player.isPassenger() || player.isFallFlying()) return "Waiting for player";
        // Keep swimming even when drowning or burning. A menu, lost input or
        // another module still takes precedence over this emergency movement.
        if (controlling() && (player.isInWater() || player.isInLava())) return null;
        if (player.getHealth() <= 8 || player.isOnFire()
                || !escape.nearby() && (player.getHealth() < health || player.hurtTime > 0))
            return "Waiting for health to recover";
        if (player.getAirSupply() < 100) return "Waiting for air";
        return null;
    }

    /** Run before vanilla reads the keys and again before choosing any action. */
    public void guard(Minecraft mc) {
        if (status == Status.IDLE) return;
        if (settings != settings()) { cancel(); return; }
        if (player == null) return;
        if (!sameSession(mc)) { disconnected(); return; }
        if (!controlling()) return;
        escape.scan(level, player);
        String issue = interruption(mc);
        health = player.getHealth();
        if (issue != null) { yieldControl(issue); return; }
        driver.maintainControl();
        if (player.isInWater() || player.isInLava()) {
            footing = null;
            if (!miner.waiting()) miner.abort(mc);
            var exit = navigation.dryExit(level, player.blockPosition());
            driver.surface(exit);
            reason = exit != null ? "Returning to dry tunnel" : "Rising out of fluid";
            return;
        }
        driver.endSwim();
        if (recovery.active() || footing != null) return;
        if (escape.nearby() && (!escape.active() || crossing != null && !escape.safer(crossing.from(), escape.heading()))) {
            driver.hold();
            return;
        }
        var face = driver.requiredClearance();
        if (face != null && (!miner.confirmed(face) || step == null || !step.to().equals(face)
                || !crawling() || SafetyChecks.inspect(level, step) != null || firstCut(step) != null
                || obstructed(step))) driver.hold();
        if (entry != null) {
            String risk = entry.risk(mc);
            if (risk != null) abandonCrawl(risk);
        } else if (crossing != null) {
            var risk = SafetyChecks.inspect(level, crossing);
            if (risk != null || firstCut(crossing) != null || obstructed(crossing)) {
                driver.hold();
                if (player.onGround() && player.blockPosition().equals(feet)) invalidateStep(mc);
                else defer(risk != null ? risk.message() : "Passage changed during movement", 5);
            }
        }
    }

    private void retry(Minecraft mc, BlockPos here) {
        String issue = interruption(mc);
        health = player.getHealth();
        if (issue != null || player.isInWater() || player.isInLava() || player.isCrouching()) {
            settled = 0;
            reason = issue != null ? issue : "Waiting for dry footing";
            return;
        }
        if (retryIn > 0) { retryIn--; return; }
        int range = returning ? 2 : TunnelPathfinder.AHEAD;
        if (here.distSqr(feet) > range * range) {
            reason = "Waiting near " + feet.toShortString();
            settled = 0;
            return;
        }
        var support = SafetyChecks.floor(level, here.below());
        if (!player.onGround() || player.getDeltaMovement().horizontalDistanceSqr() >= .04 * .04
                || !level.noCollision(player, player.getBoundingBox().deflate(.001))
                || (here.getY() <= route.targetY() && support != null && support.risk() != SafetyChecks.Risk.DROP)) {
            reason = "Waiting for stable ground";
            settled = 0;
            return;
        }
        if (++settled < 2) return;
        if (entry != null && (!entry.reconcile(here) || entry.risk(mc) != null)) {
            entry = null;
            crawlCooldown = 200;
        }
        feet = here;
        navigation.arrived(here);
        returning = false;
        crossing = step = null;
        acquire(mc);
        reason = "Replanning from safe ground";
    }

    private void abandonCrawl(String issue) {
        // Leave a changed or unconfirmed trapdoor alone. Route around it, or keep
        // crawling if we are already under a solid roof. Try a fresh entry later.
        crawlCooldown = 200;
        entry = null;
        defer(issue, 10);
    }

    private void detour(Minecraft mc, String issue) {
        if (footing != null) { defer(issue + " · rechecking footing", 12); return; }
        if (entry != null) { abandonCrawl(issue); return; }
        if (feet.getY() > route.targetY()) { defer(issue + " · retrying shaft", 10); return; }
        navigation.avoid(step != null ? step : crossing, player.tickCount);
        driver.hold();
        if (!player.blockPosition().equals(feet) || !player.onGround()) {
            defer(issue, 8);
            return;
        }
        invalidateStep(mc);
        reason = issue + " · rerouting";
    }

    public void tick(Minecraft mc) {
        guard(mc);
        if (!running() || player == null && !attach(mc)) return;
        boolean swimming = controlling() && (player.isInWater() || player.isInLava());
        BlockPos here = player.blockPosition();
        // Keep Shift down between shaft cuts, including a fall, a tool swap
        // or a pending block update. Release it on landing at tunnel depth.
        if (controlling() && !swimming) {
            diagnostics.tick(feet.getY() - route.targetY(), crawling());
            driver.hold(!recovery.active() && footing == null && !escape.active() && inShaft(here)
                    && (here.getY() > route.targetY() || !player.onGround()));
        }
        if (crawlCooldown > 0) crawlCooldown--;
        if (rejoining && here.equals(feet)) rejoining = false;
        if (controlling() && !swimming && footing == null && !recovery.active() && !rejoining && !feet.equals(here) && !inShaft(here)
                && !(crossing != null && here.equals(crossing.to()))
                && !(entry != null && entry.contains(here))) {
            // Follow a continuous fall in our column. Do not measure a long
            // drop as a teleport from the original tunnel on the next retry.
            if (here.getY() < route.targetY() && here.getY() < feet.getY() && feet.getY() - here.getY() <= 5
                    && here.atY(feet.getY()).equals(feet)) {
                if (step != null || crossing != null || miner.engaged()) invalidateStep(mc);
                feet = here;
            } else defer("Rechecking position", 5);
        }
        if (!index.ready(level, here, settings.radius)) {
            redstone.clear();
            if (controlling() && !swimming) {
                diagnostics.terrainWait();
                reason = "Waiting for " + index.gaps() + " terrain sections";
                if (++waitTicks > 100) defer("Waiting for nearby terrain", 10);
            }
            return;
        }
        waitTicks = 0;
        hit = redstone.observe(index.find(level, here, settings), settings.redstoneCheck);
        // Record real, fully scanned stops only. Crossings can overlap mining,
        // but their destination is already confirmed clear before walking.
        if (controlling() && !swimming && footing == null && !recovery.active() && player.onGround()
                && SafetyChecks.floor(level, here.below()) == null
                && here.getY() == route.targetY() && (here.equals(feet) || inShaft(here)
                || crossing != null && here.equals(crossing.to()) || entry != null && entry.contains(here))) {
            if (!settings.surveying()) map.setLeg(null);
            map.record(here, settings.radius);
            diagnostics.mapped(here);
            maps.checkpoint();
        }
        if (hit != null) {
            maps.save();
            release();
            status = Status.FOUND;
            notice(mc, "Possible " + hit.label().toLowerCase(Locale.ROOT) + " at " + hit.pos().toShortString()
                    + " (" + Math.round(Math.sqrt(hit.pos().distSqr(here))) + " blocks) · " + hit.reason());
            return;
        }
        if (swimming) return;
        if (!controlling()) {
            if (miner.waiting()) {
                var result = miner.verify(mc);
                if (result == MiningExecutor.Result.TIMEOUT || result == MiningExecutor.Result.WAITING) {
                    reason = "Waiting for break confirmation";
                    return;
                }
                if (result == MiningExecutor.Result.DONE) handleResult(mc, result);
                else {
                    if (miner.targetRestored(mc)) diagnostics.restored();
                    miner.reset();
                }
            }
            retry(mc, here);
            return;
        }
        if (!recovery.active() && entry == null && !escape.active()) driver.timing.worked();
        if (rejoining) {
            if (!canRejoin(here) || ++moveTicks > 20) { defer("Rechecking position", 5); return; }
            // Keep both the cleared crossing and any in-flight cut intact.
            // A fresh cut must wait until we're back at the movement anchor.
            driver.walkTunnel(lastCrossing, feet, true);
        }
        // A slow cut, tool change or unconfirmed break can span this boundary.
        // Change the movement anchor without touching the mining executor.
        if (crossing != null && here.equals(crossing.to()) && player.onGround()
                && !(crawling() && leavingCrawl(crossing))
                && (step != null || navigation.straightAhead(route, crossing))) arrive();
        // A confirmation is the end of the previous action. With no extra delay
        // we can issue this tick's input immediately, still only one cut per tick.
        if (miner.waiting()) {
            if (!finishPendingCut(mc, here)) return;
        } else if (miner.observedBreak() && level.getBlockState(miner.target()).isAir()) {
            if (mc.gameMode.isDestroying()) mc.gameMode.stopDestroyBlock();
            handleResult(mc, MiningExecutor.Result.DONE);
            if (delay > 0) return;
        }
        if (recovery.active()) { recover(mc, here); return; }
        if (footing != null) {
            if (escape.nearby() && !footing.pending() && here.getY() >= route.targetY() && player.onGround()) {
                footing = null;
                feet = here;
                invalidateStep(mc);
            } else {
                repairFloor(mc, here);
                return;
            }
        }
        if (here.getY() < route.targetY()) {
            if (!player.onGround()) { reason = "Checking landing"; return; }
            feet = here;
            startRepair(mc, FootingRecovery.climb(mc, here, route.heading(), settings), "No safe way up · rechecking");
            return;
        }
        if ((escape.active() || escape.nearby()) && redstone.remaining() == 0 && here.getY() >= route.targetY()) {
            flee(mc, here);
            return;
        }
        if (rejoining) {
            if (miner.holdingAttack()) handleResult(mc, miner.mine(mc, driver, miner.target(), settings.reserve));
            return;
        }
        if (delay > 0) { delay--; return; }
        // Let a validated cut or cleared crossing wind down while the evidence
        // is rechecked. Never begin another cut or place a trapdoor during it.
        if (redstone.remaining() > 0 && !miner.holdingAttack()) {
            if (crossing != null) walkCleared();
            return;
        }
        if (feet.getY() > route.targetY()) {
            digDown(mc, here);
            return;
        }
        if (entry != null) {
            String issue = entry.tick(mc, driver, settings.reserve);
            if (issue != null) { abandonCrawl(issue); return; }
            reason = entry.label();
            if (entry.cut() != null) handleResult(mc, miner.mine(mc, driver, entry.cut(), settings.reserve));
            else if (entry.done()) {
                feet = entry.inside;
                navigation.arrived(entry.doorway);
                navigation.arrived(feet);
                navigation.invalidate();
                entry = null;
                step = null;
                retries = moveTicks = 0;
            }
            return;
        }
        var floor = SafetyChecks.floor(level, feet.below());
        if (floor != null) {
            if (floor.risk() == SafetyChecks.Risk.DROP && player.onGround() && !crawling()) {
                startRepair(mc, FootingRecovery.around(mc, here, route.heading(), route.targetY(), settings, false),
                        floor.message());
            } else defer(floor.message(), 8);
            return;
        }
        if (driver.timing.due() && !miner.engaged()) {
            // Finish a cleared crossing without starting the next cut ahead
            // of our feet. This also makes room for rests with instant tools.
            if (crossing != null) { walkCleared(); return; }
            if (player.onGround() && here.equals(feet) && rest()) return;
        }
        if (crossing != null && step == null) { advance(mc); return; }
        if (crossing == null && !miner.holdingAttack() && !player.onGround()) { defer("Waiting to land", 4); return; }
        if (step == null) {
            step = navigation.next(level, player, settings, route, feet, crawling());
            if (step == null) {
                if (navigation.failure() != null) {
                    var gap = SafetyChecks.floor(level, feet.relative(route.heading()).below());
                    if (settings.preferExits() && !crawling() && gap != null && gap.risk() == SafetyChecks.Risk.DROP)
                        startRepair(mc, FootingRecovery.around(mc, here, route.heading(), route.targetY(), settings, true),
                                navigation.failure());
                    else defer(navigation.failure(), 30);
                }
                else reason = "Planning A* route";
                return;
            }
            // A speculative plan must never rotate the current cut. Commit a
            // new heading only after the previous crossing has finished.
            navigation.commit();
            if (navigation.plan().heading() != route.heading()) {
                completedLegs = progress();
                route = navigation.plan();
                turnReason = navigation.chunkTurn() ? "New chunk" : navigation.bypass() ? "Left dead end"
                        : surveyPass() > 1 ? "Next pass" : "Left old trail";
                navigation.turned(settings.preferExits());
            }
        }
        var obstacle = SafetyChecks.inspect(level, step);
        if (obstacle != null) {
            invalidateStep(mc);
            return;
        }

        BlockPos cut = firstCut(step);
        if (cut != null) { mineTunnel(mc, cut); return; }
        if (miner.engaged()) { miner.abort(mc); return; }
        // Fast tools can finish the entire next column before we arrive.
        // Never skip a walk or mine a third column through two empty cells.
        if (crossing != null) { walkCleared(); return; }
        if (obstructed(step)) { detour(mc, "Passage obstructed"); return; }
        if (!step.crawl() && settings.crawl && crawlCooldown == 0 && navigation.straightAhead(route, step)
                && feet.getY() == route.targetY() && freeSlots(player) > 0) {
            entry = CrawlEntry.prepare(mc, step, route.heading());
            if (entry != null) return;
        }
        crossing = step;
        step = null;
        advance(mc);
    }

    private BlockPos firstCut(Step column) {
        for (var p : column.cuts()) if (!level.getBlockState(p).isAir()) return p;
        return null;
    }

    /** Emergency steps still use the same ray, inventory, terrain and acknowledgement checks. */
    private void flee(Minecraft mc, BlockPos here) {
        if (!player.onGround()) { reason = "Avoiding hostile · landing"; return; }
        if (!escape.active()) {
            invalidateStep(mc);
            entry = null;
            lastCrossing = null;
            rejoining = false;
            feet = here;
            escape.begin();
            crawlCooldown = 60;
        }
        if (crossing != null) {
            if (here.equals(crossing.to())) arrive();
            else if (!escape.safer(crossing.from(), escape.heading()) || obstructed(crossing)
                    || SafetyChecks.inspect(level, crossing) != null || firstCut(crossing) != null) {
                invalidateStep(mc);
            } else {
                reason = "Moving away from hostile";
                if (move(crossing.to())) arrive();
                return;
            }
        }
        if (!escape.nearby() && !miner.engaged()) {
            var away = escape.heading();
            invalidateStep(mc);
            escape.reset();
            if (away != null) {
                completedLegs = progress();
                Direction next = settings.adaptiveRouting ? away : route.heading();
                route = new TunnelPlanner(here, next, route.targetY());
                navigation.resumeAfterEscape(here, next, settings);
                turnReason = "Cleared hostile";
            }
            reason = "Resuming search";
            return;
        }
        if (step != null && (!escape.safer(feet, escape.heading()) || SafetyChecks.inspect(level, step) != null
                || obstructed(step))) invalidateStep(mc);
        if (step == null) step = escape.choose(level, player, settings, navigation, here, route.heading(), crawling());
        if (step == null) { defer("No safe exit from hostile", 6); return; }
        if (delay > 0) { delay--; return; }
        BlockPos cut = firstCut(step);
        if (cut == null) {
            crossing = step;
            step = null;
            reason = "Moving away from hostile";
            return;
        }
        if (!miner.holdingAttack() && !driver.centerInCell(here, .2)) {
            reason = "Turning away from hostile";
            return;
        }
        handleResult(mc, miner.mine(mc, driver, cut, settings.reserve));
        if (controlling() && miner.engaged()) reason = "Mining away from hostile";
    }

    private boolean leavingCrawl(Step column) {
        return column.crawl() && level.getBlockState(column.to().above()).isAir();
    }

    private boolean obstructed(Step column) {
        var box = new AABB(column.to()).expandTowards(0, column.crawl() && !leavingCrawl(column) ? 0 : .8, 0).deflate(.01);
        return !level.noCollision(player, box) || !level.getEntities(player, box, e -> e.isPickable()).isEmpty();
    }

    /** Only start the queued straight successor. Turns still need a settled
     * position, and an unconfirmed previous break never reaches this method. */
    private void advance(Minecraft mc) {
        // Leave the low roof before selecting another cut. The next plan
        // must use the pose the player actually has in the open passage.
        if (leavingCrawl(crossing)) { walkCleared(); return; }
        navigation.planAhead(level, player, settings, route, crossing);
        Step next = navigation.straightSuccessor(route, crossing);
        if (next != null && player.onGround() && crawling() == next.crawl()
                && SafetyChecks.inspect(level, next) == null) {
            BlockPos cut = firstCut(next);
            if (cut != null && driver.canReachAhead(cut, route.heading())) {
                step = navigation.takeSuccessor();
                mineTunnel(mc, cut);
                return;
            }
            // Keep the same approach speed while the upper face is coming
            // into view. One tick of unrestricted sprint here causes a lurch.
            if (cut != null && driver.advanceInCell(crossing.to(), route.heading(), settings.actionDelay, false)
                    != Approach.UNAVAILABLE) {
                driver.waitingForToolOrAim();
                reason = "Advancing";
                return;
            }
        }
        walkCleared();
    }

    private void mineTunnel(Minecraft mc, BlockPos cut) {
        Approach approach = step.to().equals(step.from().relative(route.heading()))
                ? driver.advanceInCell(step.from(), route.heading(), settings.actionDelay, !miner.engaged())
                : Approach.UNAVAILABLE;
        if (approach == Approach.CLOSING) {
            reason = "Advancing";
            return;
        }
        boolean inStride = approach == Approach.READY;
        if (!inStride && !miner.holdingAttack()
                && Vec3.atBottomCenterOf(feet).subtract(player.position()).horizontalDistance() > .23) {
            if (crossing != null) walkCleared();
            else move(feet);
            return;
        }
        var result = miner.mine(mc, driver, cut, settings.reserve);
        if (inStride && (result == MiningExecutor.Result.AIMING || result == MiningExecutor.Result.EQUIPPING))
            driver.waitingForToolOrAim();
        // A* may need several tick budgets for a slow tool. Start as soon
        // as we work on the last queued column, before its final confirmation.
        if (result == MiningExecutor.Result.MINING || result == MiningExecutor.Result.WAITING)
            navigation.planAhead(level, player, settings, route, step);
        handleResult(mc, result);
    }

    private void walkCleared() {
        reason = crossing.to().equals(feet.relative(route.heading())) ? "Advancing" : "Detouring";
        if (move(crossing.to())) arrive();
    }

    private void arrive() {
        lastCrossing = crossing;
        feet = crossing.to();
        navigation.arrived(feet);
        crossing = null;
        moveTicks = 0;
        if (step == null) retries = 0;
    }

    private boolean inShaft(BlockPos here) {
        return feet.getY() > route.targetY() && here.getX() == feet.getX() && here.getZ() == feet.getZ()
                && here.getY() <= feet.getY() && here.getY() >= route.targetY();
    }

    private boolean rest() {
        int ticks = driver.timing.rest();
        if (ticks == 0) return false;
        diagnostics.pause();
        // tick() has already cleared movement. Keep control, discovery scans,
        // emergency swimming and the normal interruption checks active.
        reason = "Micro-break · " + ticks + " ticks";
        return true;
    }

    /** Return true when the normal mining checks can run again this tick. */
    private boolean finishPendingCut(Minecraft mc, BlockPos here) {
        var result = miner.verify(mc);
        var cut = miner.target();
        if (result == MiningExecutor.Result.WAITING && !recovery.active() && !rejoining
                && entry == null && settings.actionDelay == 0 && !driver.timing.due() && redstone.remaining() == 0)
            miner.continueCooldown(mc);
        if (result == MiningExecutor.Result.REFUSED && !recovery.active() && inShaft(here)
                && !cut.equals(retriedShaftCut) && cut.getY() >= route.targetY()
                && here.below().equals(cut) && miner.targetRestored(mc)
                && SafetyChecks.floor(level, cut) == null
                && level.noCollision(player, player.getBoundingBox().deflate(.001))) {
            // The floor can reappear a tick before vanilla reports a landing.
            // Keep checking it, then retry once through digDown without counting a break.
            if (!player.onGround()) { reason = "Waiting to land"; return false; }
            retriedShaftCut = cut;
            diagnostics.restored();
            miner.reset();
            return true;
        }
        if (result == MiningExecutor.Result.REFUSED && step != null && entry == null
                && !recovery.active() && retries == 0 && miner.targetRestored(mc)) {
            // Retry through the normal terrain, tool and crosshair checks.
            // A second refusal still marks the cell as blocked.
            diagnostics.restored();
            miner.reset();
            retries++;
            delay = settings.actionDelay;
            reason = "Rechecking restored block";
            return delay == 0;
        }
        handleResult(mc, result);
        if (result == MiningExecutor.Result.WAITING && step != null && entry == null && !escape.active() && !escape.nearby()
                && !recovery.active() && step.to().equals(step.from().relative(route.heading()))
                && SafetyChecks.inspect(level, step) == null)
            driver.advanceInCell(step.from(), route.heading(), settings.actionDelay, false);
        return result == MiningExecutor.Result.DONE && delay == 0;
    }

    private void startRepair(Minecraft mc, FootingRecovery repair, String blocked) {
        if (repair == null) { defer(blocked, 12); return; }
        invalidateStep(mc);
        escape.reset();
        entry = null;
        rejoining = false;
        lastCrossing = null;
        driver.hold();
        footing = repair;
        reason = "Finding stable ground";
    }

    private void repairFloor(Minecraft mc, BlockPos here) {
        diagnostics.repairing();
        if (delay > 0) { delay--; return; }
        String issue = footing.tick(mc, driver, settings, miner.holdingAttack() ? miner.target() : null);
        if (issue != null) { defer(issue, 15); return; }
        if (footing.done()) {
            completedLegs = progress();
            route = new TunnelPlanner(here, route.heading(), route.targetY());
            feet = here;
            footing = null;
            navigation.arrived(feet);
            navigation.invalidate();
            reason = "Stable ground · resuming search";
        } else if (footing.cut() != null) {
            handleResult(mc, miner.mine(mc, driver, footing.cut(), settings.reserve));
        } else reason = footing.label();
    }

    /** Gravity advances the player independently of the current shaft cut. */
    private void digDown(Minecraft mc, BlockPos here) {
        boolean continuing = miner.holdingAttack();
        if (player.onGround() && !feet.equals(here)) {
            feet = here;
            navigation.arrived(here);
            step = null;
            retries = 0;
            if (feet.getY() == route.targetY()) {
                if (miner.engaged()) miner.abort(mc);
                navigation.invalidate();
                reason = "Planning level tunnel";
                return;
            }
        }
        // Check the actual downward ray before steering. Even after a full
        // replan, don't walk back to the middle of a known unsafe shaft.
        var cut = continuing ? miner.target() : driver.shaftTarget(route.targetY());
        if (cut != null && !checkShaftCut(mc, here, cut)) return;
        if (!continuing && player.onGround() && !driver.centerInCell(feet, .18)) {
            diagnostics.centering();
            reason = "Centering over shaft";
            return;
        }
        if (driver.timing.due() && !continuing) {
            // A string of midair starts can otherwise postpone a due rest all
            // the way to the bottom. Let gravity finish the current drop first.
            if (!player.onGround()) { reason = "Waiting to land"; return; }
            if (SafetyChecks.floor(level, here.below()) == null && rest()) return;
        }
        if (cut == null) {
            reason = "Descending to Y " + route.targetY();
            return;
        }
        handleResult(mc, miner.mine(mc, driver, cut, settings.reserve));
    }

    private boolean checkShaftCut(Minecraft mc, BlockPos here, BlockPos cut) {
        var state = level.getBlockState(cut);
        // Do not restart the break when the player's feet cross a Y boundary.
        if (miner.holdingAttack() && !miner.sameShaftCut(mc, driver, state)) {
            miner.abort(mc);
            return false;
        }
        if (state.isAir()) {
            if (miner.engaged()) miner.abort(mc);
            reason = "Descending to Y " + route.targetY();
            return false;
        }
        var landing = SafetyChecks.landing(level, cut, route.targetY());
        if (landing != null || state.getDestroySpeed(level, cut) < 0) {
            if (miner.engaged()) miner.abort(mc);
            if (!player.onGround()) { reason = "Checking shaft landing"; return false; }
            startRepair(mc, FootingRecovery.around(mc, here, route.heading(), route.targetY(), settings, false),
                    landing == null ? "Shaft blocked" : landing.message());
            return false;
        }
        return true;
    }

    private boolean move(BlockPos destination) {
        boolean straight = !escape.active() && crossing != null && (step != null || navigation.straightAhead(route, crossing))
                && !driver.timing.due() && redstone.remaining() == 0;
        if (driver.walkTunnel(crossing != null ? crossing : step, destination, straight)) {
            moveTicks = 0;
            return true;
        }
        if (++moveTicks > 35) {
            driver.hold();
            moveTicks = 0;
            if (++retries > 2) detour(Minecraft.getInstance(), "Cannot reach " + destination.toShortString());
        }
        return false;
    }

    private void invalidateStep(Minecraft mc) {
        miner.abort(mc);
        navigation.invalidate();
        crossing = step = null;
        moveTicks = retries = 0;
        reason = "Terrain changed · replanning";
    }

    private void handleResult(Minecraft mc, MiningExecutor.Result result) {
        switch (result) {
            case EQUIPPING -> reason = player.getMainHandItem().isEmpty() ? "Switching to empty hand"
                    : "Equipping " + player.getMainHandItem().getHoverName().getString();
            case SWAP_FAILED -> defer("Retrying tool swap", 20);
            case AIMING -> reason = "Aligning tool";
            case DESCENDING -> reason = "Descending to Y " + route.targetY();
            case MINING -> reason = mc.gameMode.isDestroying()
                    ? "Mining " + level.getBlockState(miner.target()).getBlock().getName().getString()
                    : "Mining cooldown";
            case WAITING -> reason = "Confirming break";
            case DONE -> {
                index.invalidate(miner.target());
                if (miner.waiting()) {
                    diagnostics.confirmed(miner.confirmationTicks());
                    if (driver != null) driver.confirmedAfter(miner.confirmationTicks());
                }
                miner.releaseAttack(mc);
                miner.reset();
                retriedShaftCut = null;
                breaks++;
                retries = 0;
                delay = settings.actionDelay;
                reason = "Checking next cut";
            }
            case REALIGN -> {
                miner.abort(mc);
                if (++retries > 2) detour(mc, "Cannot reach block face");
            }
            case NO_TOOL -> {
                if (entry != null) abandonCrawl("No tool for crawl entry");
                else if (feet.getY() > route.targetY()) defer("Waiting for a suitable tool", 20);
                else invalidateStep(mc); // Recalculate with the remaining tools.
            }
            case REFUSED, TIMEOUT -> {
                if (result == MiningExecutor.Result.TIMEOUT) diagnostics.timeout();
                else if (miner.targetRestored(mc)) diagnostics.restored();
                miner.abort(mc);
                if (miner.waiting() && result == MiningExecutor.Result.TIMEOUT) {
                    defer("Waiting for break confirmation", 5);
                    return;
                }
                miner.reset();
                detour(mc, result == MiningExecutor.Result.REFUSED ? "Break rejected" : "Mining stalled");
            }
        }
    }
}
