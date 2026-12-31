package com.myhd2.hd2objectives.core;

import java.util.*;

/** Bounded, mission-local DAG. A threshold equal to the edge count is AND,
 * a single predecessor is a sequence, a named exclusive group is a route choice.
 * Enumerating all reachable subsets is cheap with at most eight physical sites. */
public final class ObjectiveGraph {
    public record Node(String id, List<String> requires, int k, String exclusive, boolean primary) {
        public Node {
            requires=List.copyOf(requires);
            if (id==null || id.isBlank() || id.length()>40 || k<0 || k>requires.size()
                    || (k==0)!=requires.isEmpty() || new HashSet<>(requires).size()!=requires.size())
                throw new IllegalArgumentException("invalid dependency threshold: "+id);
        }
    }
    public enum State { LOCKED, AVAILABLE, ACTIVE, COMPLETE, SKIPPED, RETRY }
    private final List<Node> nodes;
    private final int[] parents,exclusive;
    private final int finish;
    private int completed,active,retry;

    public ObjectiveGraph(List<Node> definitions,String terminal) {
        nodes=List.copyOf(definitions);
        if(nodes.isEmpty() || nodes.size()>8)throw new IllegalArgumentException("site count");
        parents=new int[nodes.size()];
        exclusive=new int[nodes.size()];
        var ids=new HashSet<String>();
        int primaries=0;
        for(int i=0;i<nodes.size();i++){
            var n=nodes.get(i);
            if(!ids.add(n.id()))throw new IllegalArgumentException("duplicate "+n.id());
            if(n.primary())primaries|=1<<i;
        }
        finish=bit(terminal);
        if((finish&primaries)==0)throw new IllegalArgumentException("no main terminal");
        for(int i=0;i<nodes.size();i++){
            var n=nodes.get(i);
            for(String id:n.requires())parents[i]|=bit(id);
            if(n.primary() && (parents[i]&~primaries)!=0)throw new IllegalArgumentException("optional dependency");
            if(n.exclusive()!=null)for(int j=0;j<nodes.size();j++)
                if(i!=j && n.exclusive().equals(nodes.get(j).exclusive()))exclusive[i]|=1<<j;
            if((exclusive[i]&primaries)!=0 && !n.primary())throw new IllegalArgumentException("optional fork");
        }
        int sorted=0;
        for(int pass=0;pass<nodes.size();pass++)for(int i=0;i<nodes.size();i++)
            if((parents[i]&~sorted)==0)sorted|=1<<i;
        if(Integer.bitCount(sorted)!=nodes.size())throw new IllegalArgumentException("dependency cycle");
        int ancestors=finish;
        for(int pass=0;pass<nodes.size();pass++)for(int i=0;i<nodes.size();i++)
            if((ancestors&(1<<i))!=0)ancestors|=parents[i];
        if(ancestors!=primaries)throw new IllegalArgumentException("disconnected primary");
        boolean[] reachable=new boolean[1<<nodes.size()];
        reachable[0]=true;
        int seen=0;
        for(int set=0;set<reachable.length;set++)if(reachable[set]){
            seen|=set;
            boolean canAdvance=false;
            for(int i=0;i<nodes.size();i++)if(eligible(i,set)){
                reachable[set|1<<i]=true;
                if(nodes.get(i).primary())canAdvance=true;
            }
            if((set&finish)==0 && !canAdvance)throw new IllegalArgumentException("unwinnable route");
        }
        if(seen!=sorted)throw new IllegalArgumentException("unreachable site");
    }
    private int bit(String id) {
        for(int i=0;i<nodes.size();i++)if(nodes.get(i).id().equals(id))return 1<<i;
        throw new IllegalArgumentException("missing site "+id);
    }
    private boolean eligible(int i,int set) {
        return (set&((1<<i)|exclusive[i]))==0 && Integer.bitCount(set&parents[i])>=nodes.get(i).k();
    }
    public State state(String id){
        int b=bit(id),i=Integer.numberOfTrailingZeros(b);
        if((completed&b)!=0)return State.COMPLETE;
        if((completed&exclusive[i])!=0)return State.SKIPPED;
        if(!eligible(i,completed))return State.LOCKED;
        if((retry&b)!=0)return State.RETRY;
        return (active&b)!=0?State.ACTIVE:State.AVAILABLE;
    }
    public boolean begin(String id){
        State s=state(id);
        if(s!=State.AVAILABLE && s!=State.RETRY)return false;
        int b=bit(id);
        active|=b; retry&=~b;
        return true;
    }
    public boolean retry(String id) {
        if(state(id)!=State.ACTIVE)return false;
        int b=bit(id);
        active&=~b; retry|=b;
        return true;
    }
    public boolean finish(String id){
        int b=bit(id);
        if(!eligible(Integer.numberOfTrailingZeros(b),completed))return false;
        completed|=b;active&=~b;retry&=~b;
        return true;
    }
    public boolean complete(){return (completed&finish)!=0;}
    public int count(String id){return Integer.bitCount(completed&parents[Integer.numberOfTrailingZeros(bit(id))]);}
}
