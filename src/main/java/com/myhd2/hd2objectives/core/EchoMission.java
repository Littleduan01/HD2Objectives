package com.myhd2.hd2objectives.core;

import java.util.*;

/** M01/S01/S02. All writes are on the logical server. No inventory representation:
 * a full hotbar cannot lose a quest item, and dropping an ordinary stack cannot clone it.
 * Locations and bearings are resolved by the world adapter, never accepted from a packet. */
public final class EchoMission {
    public static final List<String> SLOTS=List.of("A","B","C","D","S01","S02");
    public static final int SAMPLE=120, SEND=240, SCAN=120, HOIST=60;
    public enum Device { LOCKED, CALL, BEACON, INBOUND, OPEN, CARRIED, DROPPED, SAMPLING, READY, UPLOAD, DONE }
    public enum Radar { RAISE, FIRST, SECOND, SECTOR, READY, UPLOAD, DONE }
    public enum Cargo { FIND, CARRY, HOOKED, MOVING, DONE }
    public enum Action { CONNECT, INSTALL, RECOVER, DISH, PICK_BOX, HOOK, LEVER }
    public record Request(UUID mission,UUID attempt,String slot,UUID actor,long sequence,int step) {}
    public record Point(int x,int y,int z) {}
    private final UUID mission;
    private UUID attempt;
    private final ObjectiveGraph graph;
    private final int bearing;
    private final int[] versions=new int[SLOTS.size()];
    private final Map<UUID,Long> receipts=new HashMap<>();
    private int revision;
    private final Set<UUID> crew=new HashSet<>();
    public void members(Collection<UUID> eligible) {
        crew.clear();
        if(!closed && eligible.size()<=4)crew.addAll(eligible);
    }
    public boolean member(UUID id){return !closed && crew.contains(id);}
    private Device device=Device.LOCKED;
    private Radar radar=Radar.RAISE;
    private Cargo cargo=Cargo.FIND;
    private UUID call,carrier,boxCarrier;
    private Point dropped;
    private long deadline,lastTick=Long.MIN_VALUE;
    private int sample,upload,scan,lift,sector=-1;
    private boolean closed;
    private int deliveries;
    public EchoMission(UUID mission,long seed) {
        this.mission=Objects.requireNonNull(mission);
        bearing=Math.floorMod(seed,8)*45;
        graph=new ObjectiveGraph(SLOTS.stream().map(s->new ObjectiveGraph.Node(s,
                s.equals("D")?SLOTS.subList(0,3):List.of(),s.equals("D")?2:0,null,!s.startsWith("S"))).toList(),"D");
    }
    public boolean bind(UUID attempt) {
        if(closed || attempt==null)return false;
        if(this.attempt==null)this.attempt=attempt;
        return attempt.equals(this.attempt);
    }
    public UUID mission(){return mission;}
    public UUID attempt(){return attempt;}
    public UUID call(){return call;}
    public UUID carrier(){return carrier;}
    public UUID boxCarrier(){return boxCarrier;}
    public Point dropped(){return dropped;}
    public Device device(){return device;}
    public Radar radar(){return radar;}
    public Cargo cargo(){return cargo;}
    public int sector(){return sector;}
    public int revision(){return revision;}
    public int step(String slot){return versions[SLOTS.indexOf(slot)];}
    public boolean unlocked(){return !closed && device!=Device.LOCKED;}
    public boolean complete(){return !closed && graph.complete();}
    public boolean done(String slot){return graph.state(slot)==ObjectiveGraph.State.COMPLETE;}
    public int stations(){return graph.count("D");}
    public int interferenceRadius(){return stations()<3?44:22;}
    public int targetYaw(){return (bearing+(radar==Radar.SECOND?135:0))%360;}
    public int deliveryMask(){return deliveries;}
    public boolean visiblePoi(int x,int z) {return !closed && radar==Radar.DONE && sector==quadrant(x,z);}
    public static int quadrant(int x,int z){return (x<0?0:1)+(z<0?0:2);}
    public static int facingSector(double yaw){
        double r=Math.toRadians(yaw);
        return quadrant(-Math.sin(r)<0?-1:1,Math.cos(r)<0?-1:1);
    }
    private void changed(String slot){versions[SLOTS.indexOf(slot)]++;revision++;}
    private void device(Device next){device=next;changed("D");}
    private void radar(Radar next){radar=next;changed("S01");}
    private void cargo(Cargo next){cargo=next;changed("S02");}

    /** A delayed packet cannot skip a stage. A monotonic nonce also rejects same-step replay. */
    public boolean act(Request r,Action action,double yaw) {
        if(closed || attempt==null || r==null || !mission.equals(r.mission) || !attempt.equals(r.attempt)
                || r.actor==null || r.slot==null || !SLOTS.contains(r.slot) || r.step!=step(r.slot) || !Double.isFinite(yaw)
                || r.sequence<=receipts.getOrDefault(r.actor,0L) || done(r.slot)
                || receipts.size()>=4 && !receipts.containsKey(r.actor))return false;
        receipts.put(r.actor,r.sequence);
        switch(r.slot){
            case "A","B","C" -> {
                if(action!=Action.CONNECT || !graph.finish(r.slot))return false;
                changed(r.slot);
                if(stations()==2)device(Device.CALL);
                return true;
            }
            case "D" -> {
                if(action==Action.RECOVER && device==Device.DROPPED && !r.actor.equals(boxCarrier)){
                    carrier=r.actor; dropped=null; device(Device.CARRIED);return true;
                }
                if(action!=Action.INSTALL || device!=Device.CARRIED || !r.actor.equals(carrier))return false;
                carrier=null;device(Device.SAMPLING);return true;
            }
            case "S01" -> {
                if(action!=Action.DISH)return false;
                switch(radar) {
                    case RAISE -> {graph.begin("S01");radar(Radar.FIRST);}
                    case FIRST,SECOND -> {
                        if(Math.abs(Math.IEEEremainder(yaw-targetYaw(),360))>12)return false;
                        radar(radar==Radar.FIRST?Radar.SECOND:Radar.SECTOR);
                    }
                    case SECTOR -> {sector=facingSector(yaw);radar(Radar.READY);}
                    default -> {return false;}
                }
                return true;
            }
            case "S02" -> {
                if(cargo==Cargo.FIND && action==Action.PICK_BOX && !r.actor.equals(carrier)){
                    graph.begin("S02");boxCarrier=r.actor; cargo(Cargo.CARRY);return true;
                }
                if(cargo==Cargo.CARRY && action==Action.HOOK && r.actor.equals(boxCarrier)){
                    boxCarrier=null;cargo(Cargo.HOOKED);return true;
                }
                if(cargo==Cargo.HOOKED && action==Action.LEVER){cargo(Cargo.MOVING);return true;}
                return false;
            }
            default -> {return false;}
        }
    }
    public boolean claim(UUID id,long tick,long timeout) {
        if(closed || attempt==null || device!=Device.CALL || id==null || timeout<1 || timeout>3600)return false;
        graph.begin("D");call=id;deadline=tick+timeout;device(Device.BEACON);return true;
    }
    public boolean inbound(UUID id,long tick,long timeout){
        if(!matches(id,Device.BEACON) || tick>=deadline || timeout<1 || timeout>3605)return false;
        deadline=tick+timeout;device(Device.INBOUND);return true;
    }
    private boolean matches(UUID id,Device phase){return !closed && id!=null && id.equals(call) && device==phase;}
    public boolean open(UUID id,long tick){
        if(!matches(id,Device.INBOUND) || tick>=deadline)return false;
        device(Device.OPEN);return true;
    }
    public boolean take(UUID id,UUID actor){
        if(!matches(id,Device.OPEN) || actor==null || actor.equals(boxCarrier))return false;
        carrier=actor;call=null;device(Device.CARRIED);return true;
    }
    public boolean abort(UUID id){
        if(!matches(id,Device.BEACON) && !matches(id,Device.INBOUND) && !matches(id,Device.OPEN))return false;
        call=null;graph.retry("D"); device(Device.CALL);return true;
    }
    public void lose(UUID actor,Point safe,long tick){
        if(closed || actor==null)return;
        if(actor.equals(boxCarrier)){boxCarrier=null;cargo(Cargo.FIND);}
        if(actor.equals(carrier)){
            carrier=null;dropped=safe;deadline=tick+600;
            if(safe==null)graph.retry("D");
            device(safe==null?Device.CALL:Device.DROPPED);
        }
    }
    public boolean upload(String slot){
        if(closed || attempt==null)return false;
        if("D".equals(slot) && device==Device.READY){device(Device.UPLOAD);return true;}
        if("S01".equals(slot) && radar==Radar.READY){radar(Radar.UPLOAD);return true;}
        return false;
    }
    /** Exactly one logical tick per world, never multiplied by nearby participants. */
    public void tick(long now,boolean recorderGuard,boolean receiverGuard) {
        if(closed || attempt==null || now<=lastTick)return;
        lastTick=now;
        if(now>=deadline) {
            if(device==Device.BEACON || device==Device.INBOUND)abort(call);
            if(device==Device.DROPPED){dropped=null;graph.retry("D");device(Device.CALL);}
        }
        if(device==Device.SAMPLING && ++sample>=SAMPLE)device(Device.READY);
        if(device==Device.UPLOAD && recorderGuard && ++upload>=SEND){graph.finish("D");device(Device.DONE);}
        if(radar==Radar.UPLOAD && receiverGuard && ++scan>=SCAN){graph.finish("S01");radar(Radar.DONE);}
        if(cargo==Cargo.MOVING && ++lift>=HOIST){graph.finish("S02");cargo(Cargo.DONE);}
    }
    public int progress(String slot){
        if(done(slot))return 100;
        return switch(slot){
            case "D" -> switch(device) {
                case LOCKED, CALL -> 0;
                case BEACON, INBOUND -> 10;
                case OPEN, DROPPED -> 20;
                case CARRIED -> 30;
                case SAMPLING -> 40+sample*20/SAMPLE;
                case READY, UPLOAD -> 60+upload*40/SEND;
                case DONE -> 100;
            };
            case "S01" -> Math.min(99,Math.min(4,radar.ordinal())*12+scan*52/SCAN);
            case "S02" -> Math.min(99,cargo.ordinal()*20+lift*40/HOIST);
            default -> 0;
        };
    }
    public float transmitFraction(String slot){return slot.equals("D")?(float)upload/SEND:(float)scan/SCAN;}
    public int lift(){return lift;}
    public boolean markDelivered(int box){
        if(closed || cargo!=Cargo.DONE || box<0 || box>=4 || (deliveries&(1<<box))!=0)return false;
        deliveries|=1<<box;return true;
    }
    public void close(){
        closed=true;crew.clear();receipts.clear();carrier=boxCarrier=call=null;dropped=null;
    }
}
