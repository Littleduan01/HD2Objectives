package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.*;
import com.myhd2.hd2weapons.stratagem.StratagemRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import java.util.*;

/** One registered physical station. A single shared EchoMission owns all six steps. */
final class EchoComponent implements ObjectiveComponent {
    private final Map<UUID,Integer> last=new HashMap<>();
    private int published=-1;
    static int reach(String slot){return switch(slot){case "D" -> 12;case "S02" -> 7;default -> 4;};}
    private static String slot(ObjectiveInstance i){return i.runtimeText("layout.slotId");}
    private static int facing(ObjectiveInstance i){return "north".equals(i.runtimeText("structure.facing"))?-1:1;}

    boolean engage(ObjectiveInstance i,MissionObjectiveDirector director,ServerPlayer p,long seq,int step,int tick) {
        var e=director.echo();
        UUID actor=p.getUUID();
        if(e==null || !e.member(actor) || seq<=0 || !director.isPlayerEligible(actor)
                || !i.structurePlaced() || step!=e.step(slot(i))
                || tick-last.getOrDefault(actor,tick-5)<5) return false;
        var state=StratagemRuntime.peek(actor);
        if(state!=null && state.isPlayerSession())return false;
        last.put(actor,tick);
        int sign=facing(i);
        BlockPos pos=new BlockPos(i.anchorX(),i.anchorY(),i.anchorZ());
        EchoMission.Action action;
        switch(slot(i)){
            case "A","B","C" -> action=EchoMission.Action.CONNECT;
            case "D" -> {
                if(e.device()==EchoMission.Device.DROPPED && e.dropped()!=null) {
                    var at=e.dropped();
                    pos=new BlockPos(at.x(),at.y(),at.z());
                    action=EchoMission.Action.RECOVER;
                } else action=EchoMission.Action.INSTALL;
            }
            case "S01" -> action=EchoMission.Action.DISH;
            case "S02" -> {
                switch(e.cargo()) {
                    case FIND -> {pos=pos.offset(-4*sign,0,2*sign);action=EchoMission.Action.PICK_BOX;}
                    case CARRY -> {pos=pos.offset(-4*sign,0,-2*sign);action=EchoMission.Action.HOOK;}
                    case HOOKED -> action=EchoMission.Action.LEVER;
                    default -> {return false;}
                }
            }
            default -> {return false;}
        }
        Vec3 target=Vec3.atCenterOf(pos);
        boolean local="S02".equals(slot(i)) || action==EchoMission.Action.RECOVER;
        if(p.distanceToSqr(target)>(local?2.6*2.6:4*4) || !p.level().hasChunkAt(pos)) {
            p.displayClientMessage(Component.literal(hint(e,slot(i),actor).replace("{key}","交互")),true);
            return false;
        }
        var hit=p.level().clip(new ClipContext(p.getEyePosition(),target,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,p));
        if(hit.getType()!=HitResult.Type.MISS && !hit.getBlockPos().equals(pos))return false;
        var request=new EchoMission.Request(director.missionId(),e.attempt(),slot(i),actor,seq,step);
        if(!e.act(request,action,p.getYRot())) {
            if(action==EchoMission.Action.DISH)
                p.displayClientMessage(Component.literal("信号未对准 · 方位 "+Math.floorMod(Math.round(p.getYRot()),360)+"°"),true);
            return false;
        }
        HD2Objectives.logger().info("mission={} attempt={} site={} actor={} request={} event={} version={}",
                e.mission(),e.attempt(),slot(i),actor,seq,action,e.revision());
        sync(i,director,e,actor);
        return true;
    }
    @Override public void tick(ObjectiveInstance i,MissionObjectiveDirector d,List<UUID> players,int tick) {
        if(d.echo()!=null)sync(i,d,d.echo(),null);
    }
    private void sync(ObjectiveInstance i,MissionObjectiveDirector d,EchoMission e,UUID actor){
        int progress=e.progress(slot(i));
        if(progress>0 && i.state()==ObjectiveState.AVAILABLE)d.activate(i,actor);
        if(i.progress().percent()!=progress || published!=e.revision()){
            i.progress().set(i.progress().cap()*(progress/100d));
            published=e.revision();
            d.reportProgress(i,true);
        }
    }
    @Override public void onRelease(ObjectiveInstance i,MissionObjectiveDirector d){last.clear();}
    @Override public void onStructureSync(ObjectiveInstance i,MissionObjectiveDirector d){d.syncStructure(i);}
    @Override public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance i,MissionObjectiveDirector d,double[] viewer,
                                                           boolean near,boolean interact){
        return toUiEntry(i,d,null,viewer,near,interact);
    }
    @Override public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance i,MissionObjectiveDirector d,UUID actor,
                                                          double[] viewer,boolean near,boolean interact){
        var e=d.echo();
        var base=ObjectiveUiSupport.entry(i,d,viewer,near,interact,"",0,false,i.guardState().anyFired(),"");
        String slot=slot(i);
        String label=slot.length()==1 && !"D".equals(slot)?"echo_station_"+slot.toLowerCase(Locale.ROOT):base.label();
        return new ObjectiveUiSnapshot.Entry(base.instanceId(),base.definitionId(),base.uiKey(),label,
                base.category(),base.type(),base.state(),"echo_"+e.step(slot),hint(e,slot,actor),0,1,
                e.progress(slot),base.primary(),base.anchorX(),base.anchorY(),base.anchorZ(),base.distance(),
                near,interact,base.conclusion(),0,base.guardActive(),false);
    }
    private static String hint(EchoMission e,String slot,UUID actor){
        if(e.done(slot))return "已确认";
        return switch(slot){
            case "D" -> switch(e.device()) {
                case LOCKED -> "";
                case CALL -> "在金环内投送回声记录仪";
                case BEACON, INBOUND -> "任务舱下降中";
                case OPEN -> "从舱中取出记录仪";
                case CARRIED -> Objects.equals(actor,e.carrier())?"{key} 在底座接驳记录仪":"等待队友接驳";
                case DROPPED -> "{key} 找回落地记录仪";
                case SAMPLING -> "采样中";
                case READY -> "在底座旁呼叫上传数据";
                case UPLOAD -> "留在底座 8 米内传输";
                case DONE -> "已接收";
            };
            case "S01" -> switch(e.radar()){
                case RAISE -> "{key} 升起天线";
                case FIRST,SECOND -> "{key} 对准峰值 "+(e.radar()==EchoMission.Radar.FIRST?1:2)+" · "
                        +new String[]{"南","西南","西","西北","北","东北","东","东南"}[e.targetYaw()/45];
                case SECTOR -> "{key} 面向要扫描的象限";
                case READY -> "呼叫上传 · "+new String[]{"西北","东北","西南","东南"}[e.sector()]+"区";
                case UPLOAD -> "守住雷达 6 米范围";
                case DONE -> "已上传";
            };
            case "S02" -> switch(e.cargo()){
                case FIND -> "{key} 在黄标取货箱";
                case CARRY -> Objects.equals(actor,e.boxCarrier())?"{key} 把货箱挂在吊钩下":"队友搬运中";
                case HOOKED -> "{key} 在中控台启动吊机";
                case MOVING -> "吊运中";
                case DONE -> "补给已到站";
            };
            default -> "{key} 接通侦测站 "+Math.min(2,e.stations())+"/2";
        };
    }
}
