package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.*;
import java.util.*;

/** One registered site on a multi-step operation. Never reports completion from
 * the client. A terminal is only an input anchor, not a stand-alone upload. */
final class FieldComponent implements ObjectiveComponent {
    private int published=-1;
    private static String slot(ObjectiveInstance i){return i.runtimeText("layout.slotId");}
    @Override public void tick(ObjectiveInstance i,MissionObjectiveDirector d,List<UUID> players,int tick){
        var field=d.field();
        if(field==null || !field.visible(slot(i)))return;
        int percent=field.progress(slot(i));
        if(percent>0 && i.state()==ObjectiveState.AVAILABLE)d.activate(i,null);
        if(published==field.generation(slot(i)) && percent==i.progress().percent())return;
        published=field.generation(slot(i));
        i.progress().set(i.progress().cap()*(percent/100d));
        d.reportProgress(i,true);
    }
    @Override public void onStructureSync(ObjectiveInstance i,MissionObjectiveDirector d){d.syncStructure(i);}
    @Override public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance i,MissionObjectiveDirector d,
                                                          double[] viewer,boolean near,boolean interact){
        return toUiEntry(i,d,null,viewer,near,interact);
    }
    @Override public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance i,MissionObjectiveDirector d,UUID actor,
                                                         double[] viewer,boolean near,boolean interact){
        var f=d.field();
        var b=ObjectiveUiSupport.entry(i,d,viewer,near,interact,"",0,false,i.guardState().anyFired(),"");
        String slot=slot(i);
        return new ObjectiveUiSnapshot.Entry(b.instanceId(),b.definitionId(),b.uiKey(),"field_"+slot.toLowerCase(Locale.ROOT),
                b.category(),b.type(),b.state(),"field_"+f.generation(slot),f.hint(slot,actor),0,1,
                f.progress(slot),b.primary(),b.anchorX(),b.anchorY(),b.anchorZ(),b.distance(),
                near,interact,b.conclusion(),0,b.guardActive(),false);
    }
}
