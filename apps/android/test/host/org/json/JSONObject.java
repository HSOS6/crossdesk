package org.json;
/** Host-test object builder only; NOT a JSON parser and never packaged in the app. */
public final class JSONObject {
    private final java.util.Map<String,Object> values=new java.util.HashMap<>();
    public JSONObject put(String key,Object value){values.put(key,value);return this;}
    public Object opt(String key){return values.get(key);}
    public String optString(String key){return optString(key,"");}
    public String optString(String key,String fallback){Object v=opt(key);return v instanceof String?(String)v:fallback;}
    public boolean optBoolean(String key){return Boolean.TRUE.equals(opt(key));}
    public JSONObject optJSONObject(String key){return opt(key) instanceof JSONObject?(JSONObject)opt(key):null;}
    public JSONArray optJSONArray(String key){return opt(key) instanceof JSONArray?(JSONArray)opt(key):null;}
}
