package org.json;
/** Host-test array builder only; uses Android's actual implementation on device. */
public final class JSONArray {
    private final java.util.List<Object> values=new java.util.ArrayList<>();
    public JSONArray put(Object value){values.add(value);return this;}
    public int length(){return values.size();}
    public Object opt(int index){return index>=0&&index<values.size()?values.get(index):null;}
}
