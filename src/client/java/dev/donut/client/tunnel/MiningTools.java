package dev.donut.client.tunnel;

import java.util.ArrayDeque;
import java.util.Deque;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;

/** Borrow main-inventory tools through vanilla swaps. Never click armor, offhand or a container. */
final class MiningTools {
    private record Swap(int source, int hotbar, ItemStack tool, ItemStack displaced) {}
    private final Deque<Swap> borrowed = new ArrayDeque<>();

    static int pickBudget(LocalPlayer player, int reserve) {
        int result = 0;
        for (var stack : player.getInventory().getNonEquipmentItems()) {
            if (stack.is(ItemTags.PICKAXES)) result += Math.max(0, remaining(stack) - reserve);
        }
        return result;
    }

    private static int remaining(ItemStack stack) {
        return stack.getMaxDamage() - stack.getDamageValue();
    }

    record Choice(int slot, float speed) {}

    static int bestSlot(LocalPlayer player, BlockState state, int reserve) {
        return choose(player, state, reserve).slot();
    }

    static int efficiencyLevel(LocalPlayer player, ItemStack stack) {
        if (!stack.isEnchanted()) return 0;
        var efficiency = player.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.EFFICIENCY);
        return EnchantmentHelper.getItemEnchantmentLevel(efficiency, stack);
    }

    static Choice choose(LocalPlayer player, BlockState state, int reserve) {
        var inv = player.getInventory();
        int best = -1;
        float fastest = 1;
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            var stack = inv.getItem(i);
            if (stack.isEmpty() || (stack.isDamageableItem() && remaining(stack) <= reserve)) continue;
            float speed = stack.getDestroySpeed(state);
            if (speed <= 1 || state.requiresCorrectToolForDrops() && !stack.isCorrectToolForDrops(state)) continue;
            int level = efficiencyLevel(player, stack);
            if (level > 0) speed += level * level + 1;
            // Scan the hotbar first. On an exact tie keep the currently equipped tool.
            if (speed > fastest || (speed == fastest && i == inv.getSelectedSlot())) {
                best = i;
                fastest = speed;
            }
        }
        if (best >= 0 || state.requiresCorrectToolForDrops()) return new Choice(best, fastest);
        // Soft terrain can be cleared by hand without spending pickaxe durability.
        for (int i = 0; i < Inventory.SELECTION_SIZE; i++) if (inv.getItem(i).isEmpty()) return new Choice(i, 1);
        for (int i = 0; i < Inventory.SELECTION_SIZE; i++) if (!inv.getItem(i).isDamageableItem()) return new Choice(i, 1);
        // A hotbar entirely full of tools still permits digging dirt without a shovel.
        for (int i = 0; i < Inventory.SELECTION_SIZE; i++) {
            var stack = inv.getItem(i);
            if (stack.is(ItemTags.PICKAXES) && remaining(stack) > reserve) return new Choice(i, 1);
        }
        return new Choice(-1, 1);
    }

    private static int temporarySlot(Inventory inv, int reserve) {
        for (int i = 0; i < Inventory.SELECTION_SIZE; i++) if (inv.getItem(i).isEmpty()) return i;
        for (int i = 0; i < Inventory.SELECTION_SIZE; i++) {
            var stack = inv.getItem(i);
            if (!stack.isDamageableItem() || remaining(stack) <= reserve) return i;
        }
        // Keep the previous tool available for the next change of terrain.
        return (inv.getSelectedSlot() + 1) % Inventory.SELECTION_SIZE;
    }

    private static boolean canSwap(Minecraft mc, LocalPlayer p) {
        return mc.player == p && p.isAlive() && !p.isRemoved() && mc.gameMode != null
                && p.containerMenu == p.inventoryMenu && p.inventoryMenu.getCarried().isEmpty();
    }

    private static void swap(Minecraft mc, LocalPlayer p, Swap s) {
        // Main inventory slots 9–35 use the same indices in InventoryMenu.
        mc.gameMode.handleInventoryMouseClick(p.inventoryMenu.containerId, s.source, s.hotbar, ClickType.SWAP, p);
    }

    int equip(Minecraft mc, int source, int reserve) {
        if (Inventory.isHotbarSlot(source)) return source;
        var p = mc.player;
        if (!canSwap(mc, p)) return -1;
        var inv = p.getInventory();
        int dest = temporarySlot(inv, reserve);
        var s = new Swap(source, dest, inv.getItem(source).copy(), inv.getItem(dest).copy());
        swap(mc, p, s);
        if (!ItemStack.matches(s.tool, inv.getItem(dest))) return -1;
        borrowed.push(s);
        return dest;
    }

    void restore(Minecraft mc, LocalPlayer player) {
        if (!canSwap(mc, player)) return;
        var inv = player.getInventory();
        while (!borrowed.isEmpty()) {
            var s = borrowed.pop();
            var current = inv.getItem(s.hotbar);
            // Allow normal wear. Leave changed slots alone if a pickup or server update intervened.
            if (s.tool.isDamageableItem()) s.tool.setDamageValue(current.getDamageValue());
            boolean consumed = s.tool.getItem() instanceof net.minecraft.world.item.BlockItem
                    && (current.isEmpty() || current.getCount() < s.tool.getCount()
                    && ItemStack.isSameItemSameComponents(s.tool, current));
            if ((consumed || ItemStack.matches(s.tool, current)) && ItemStack.matches(s.displaced, inv.getItem(s.source)))
                swap(mc, player, s);
        }
    }
}
