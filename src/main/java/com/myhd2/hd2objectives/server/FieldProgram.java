package com.myhd2.hd2objectives.server;

import com.myhd2.hd2core.mission.MissionWorldLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import java.util.Map;
import java.util.UUID;

/** Installed by HD2Mission, preventing a dependency cycle. The factory retains no
 * worlds and an absent implementation blocks v2 admission before READY. */
public interface FieldProgram {
    interface Factory { FieldProgram create(MissionWorldLayout layout); }
    final class Link {
        private static volatile Factory factory;
        private Link(){}
    }
    static void install(Factory factory){Link.factory=java.util.Objects.requireNonNull(factory);}
    static FieldProgram create(MissionWorldLayout layout){
        var provider=Link.factory;
        if(provider==null)throw new IllegalStateException("Missing mission field program");
        return provider.create(layout);
    }
    void tick(ServerLevel level);
    boolean use(ServerPlayer actor,String slot,long sequence,int generation);
    String hint(String slot,UUID player);
    int generation(String slot);
    int progress(String slot);
    boolean visible(String slot);
    boolean complete();
    Map<String,BlockPos> pins();
    int revision();
    void close(ServerLevel level);
}
