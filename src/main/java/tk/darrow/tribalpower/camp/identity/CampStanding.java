package tk.darrow.tribalpower.camp.identity;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import tk.darrow.tribalpower.quest.QuestEvents;
import tk.darrow.tribalpower.tribe.StandingListener;
import tk.darrow.tribalpower.tribe.TribeDefinition;
import tk.darrow.tribalpower.tribe.TribeRank;
import tk.darrow.tribalpower.tribe.TribeStanding;

/**
 * Hearth standing mirror (design 3.0 §6): every member's tribe standing change lands on the camp at 25%.
 * Registered once from the mod constructor via {@link #register()}. Kin may trade at the camp's rank when it is
 * higher than the player's own: see {@link #effectiveStanding}.
 */
public final class CampStanding implements StandingListener {
    public static final CampStanding INSTANCE=new CampStanding();
    private CampStanding(){}
    public static void register() {
        TribeStanding.addListener(INSTANCE);
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player && Camps.campOf(player.server, player.getUUID()) != null)
                reconcile(player);
        });
    }

    static void reconcile(ServerPlayer player) {
        for (TribeDefinition tribe : TribeDefinition.values()) QuestEvents.standingChanged(player, tribe);
    }
    @Override public void onStandingChanged(ServerPlayer player,TribeDefinition tribe,int delta,int total) {
        var data=Camps.data(player.server);
        var camp=data.campOf(player.getUUID());
        if (camp == null) return;
        int before = camp.standing(tribe.id());
        int after = data.mirrorStanding(camp, tribe.id(), delta);
        if (TribeRank.of(after).ordinal() <= TribeRank.of(before).ordinal()) return;
        for (var member : camp.members) {
            if (member.equals(player.getUUID())) continue;
            ServerPlayer online = player.server.getPlayerList().getPlayer(member);
            if (online != null) QuestEvents.standingChanged(online, tribe);
        }
    }
    /** Personal standing or the camp's mirrored standing, whichever is higher. */
    public static int effectiveStanding(ServerPlayer player,TribeDefinition tribe) {
        return effectiveStanding(player.server,player.getUUID(),tribe);
    }
    /** The same for a player who may be offline: the owner of a block, say. */
    public static int effectiveStanding(net.minecraft.server.MinecraftServer server,java.util.UUID player,TribeDefinition tribe) {
        return Math.max(Math.max(TribeStanding.get(server,player,tribe),Camps.campStanding(server,player,tribe.id())),
                tk.darrow.tribalpower.finale.NinthAgreement.standingFloor(server,player));
    }
}
