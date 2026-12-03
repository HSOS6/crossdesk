package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Local schemes are persistent; whether they are enabled belongs only to a live connection. */
final class RemoteKeyMappings {
    static final int MAX_PROFILES = 16, MAX_ENTRIES = 32, MAX_MACRO_STEPS = 16, MAX_JSON_CHARS = 128 * 1024;
    static final int MAX_STEP_MS = 2000, MAX_MACRO_MS = 30000;
    static final int[] MODIFIERS = {17, 16, 18, 91};

    static final class Entry {
        static final String KEY="key", MOUSE="mouse", SCROLL="scroll", WASD="joystick_wasd", ARROWS="joystick_arrows";
        final String id, name, kind;
        final int key;
        final int[] modifiers;
        static final String MACRO="macro", CHORD="chord";
        final List<Step> steps;
        // Normalized centres keep the layout usable after rotation or a size change.
        final float x, y;
        Entry(String id, String name, int key, int[] modifiers) {
            this(id, name, key, modifiers, .5f, .5f);
        }
        Entry(String id, String name, int key, int[] modifiers, float x, float y) {
            this(id,name,KEY,key,modifiers,x,y);
        }
        Entry(String id,String name,String kind,int key,int[] modifiers,float x,float y) {
            this(id,name,kind,key,modifiers,x,y,java.util.Collections.emptyList());
        }
        Entry(String id,String name,String kind,int key,int[] modifiers,float x,float y,List<Step> steps) {
            this.steps=java.util.Collections.unmodifiableList(new ArrayList<>(steps));
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.kind = kind == null ? KEY : kind;
            this.key = key;
            this.modifiers = KEY.equals(this.kind) ? normalize(modifiers) : new int[0];
            this.x = coordinate(x); this.y = coordinate(y);
        }
        Entry at(float x, float y) { return new Entry(id,name,kind,key,modifiers,x,y,steps); }
        boolean joystick(){return WASD.equals(kind)||ARROWS.equals(kind);}
        boolean macro(){return MACRO.equals(kind);}
        boolean chord(){return CHORD.equals(kind);}
        boolean structured(){return macro()||chord();}
        boolean valid(){return chord()?validChord(steps):macro()?validSteps(steps):KEY.equals(kind)?validKey(key):MOUSE.equals(kind)?key>=1&&key<=3:SCROLL.equals(kind)?key==1||key==-1:joystick();}
        int[] directions(){return WASD.equals(kind)?new int[]{87,68,83,65}:new int[]{38,39,40,37};}
        String chord(String platform) {
            if(chord()){ArrayList<String> parts=new ArrayList<>();for(Step step:steps)parts.add(MOUSE.equals(step.kind)?L10n.tr(step.key==1?"左键":step.key==2?"右键":"中键"):(RemoteShortcuts.modifierName(step.key,platform).isEmpty()?RemoteShortcuts.keyName(step.key,platform):RemoteShortcuts.modifierName(step.key,platform)));return String.join(" + ",parts);}
            if(macro())return steps.size()+L10n.tr(" 步宏");
            if(MOUSE.equals(kind))return L10n.tr(key==1?"鼠标左键":key==2?"鼠标右键":"鼠标中键");
            if(SCROLL.equals(kind))return L10n.tr(key>0?"上滚轮":"下滚轮");
            if(joystick())return WASD.equals(kind)?"W A S D":"↑ ← ↓ →";
            ArrayList<String> parts = new ArrayList<>();
            for (int modifier : modifiers) parts.add(RemoteShortcuts.modifierName(modifier, platform));
            parts.add(RemoteShortcuts.keyName(key, platform));
            return String.join(" + ", parts);
        }
    }

    /** Each step is an atomic bounded press/release, wheel tick or delay; never a command string. */
    static final class Step {
        final String kind; final int key,holdMs,delayMs; final int[] modifiers;
        Step(String kind,int key,int[] modifiers,int holdMs,int delayMs){this.kind=kind;this.key=key;this.modifiers=normalize(modifiers);this.holdMs=holdMs;this.delayMs=delayMs;}
        boolean valid(){return holdMs>=0&&holdMs<=MAX_STEP_MS&&delayMs>=0&&delayMs<=MAX_STEP_MS&&
            (Entry.KEY.equals(kind)?validKey(key):Entry.MOUSE.equals(kind)?key>=1&&key<=3&&modifiers.length==0:Entry.SCROLL.equals(kind)?(key==1||key==-1)&&holdMs==0&&modifiers.length==0:"delay".equals(kind)&&key==0&&holdMs==0&&modifiers.length==0);}
    }
    static boolean validChord(List<Step> steps){
        if(steps==null||steps.size()<2||steps.size()>4)return false;
        java.util.HashSet<String> seen=new java.util.HashSet<>();
        for(Step step:steps)if(step==null||step.holdMs!=0||step.delayMs!=0||step.modifiers.length!=0||
            !(Entry.KEY.equals(step.kind)?validKey(step.key):Entry.MOUSE.equals(step.kind)&&step.key>=1&&step.key<=3)||!seen.add(step.kind+":"+step.key))return false;
        return true;
    }
    static boolean chordIsSas(List<Step> steps){boolean ctrl=false,alt=false,del=false;for(Step s:steps)if(Entry.KEY.equals(s.kind)){ctrl|=s.key==17;alt|=s.key==18;del|=s.key==46;}return ctrl&&alt&&del;}
    static boolean validSteps(List<Step> steps){
        if(steps==null||steps.isEmpty()||steps.size()>MAX_MACRO_STEPS)return false;
        int total=0;for(Step step:steps){if(step==null||!step.valid())return false;total+=step.holdMs+step.delayMs;}return total<=MAX_MACRO_MS;
    }
    /** Testable one-shot sequencer. Cancel is synchronous and releases only this macro's ownership. */
    static final class MacroRunner {
        interface Scheduler{void post(Runnable task,long delayMs);void remove(Runnable task);}
        private final HeldInputs held; private final HeldInputs.Output output; private final Scheduler scheduler;
        private final ArrayList<Integer> activeKeys=new ArrayList<>(),activeButtons=new ArrayList<>();
        private Runnable pending;private List<Step> steps;private int index;private boolean running;
        private long generation;
        MacroRunner(HeldInputs held,HeldInputs.Output output,Scheduler scheduler){this.held=held;this.output=output;this.scheduler=scheduler;}
        boolean isRunning(){return running;}
        boolean start(List<Step> value){cancel();if(!validSteps(value))return false;steps=new ArrayList<>(value);index=0;running=true;next();return true;}
        private void later(Runnable task,long delay){
            long token=generation;
            Runnable guarded=()->{if(!running||generation!=token)return;pending=null;task.run();};
            pending=guarded;scheduler.post(guarded,delay);
        }
        private void next(){pending=null;if(!running)return;if(index>=steps.size()){cancel();return;}
            Step step=steps.get(index++);
            try{
                if(Entry.KEY.equals(step.kind)){for(int modifier:step.modifiers){held.key(modifier,true);activeKeys.add(modifier);}held.key(step.key,true);activeKeys.add(step.key);}
                else if(Entry.MOUSE.equals(step.kind)){held.button(step.key,true);activeButtons.add(step.key);}
                else if(Entry.SCROLL.equals(step.kind))output.pointer(7,step.key);
                later(()->{pending=null;if(!running)return;release();later(this::next,step.delayMs);},step.holdMs);
            }catch(RuntimeException error){cancel();}
        }
        private void release(){for(int i=activeButtons.size()-1;i>=0;i--)held.button(activeButtons.get(i),false);activeButtons.clear();for(int i=activeKeys.size()-1;i>=0;i--)held.key(activeKeys.get(i),false);activeKeys.clear();}
        void cancel(){generation++;running=false;if(pending!=null){scheduler.remove(pending);pending=null;}release();steps=null;}
    }

    /** Reference-counts overlapping keys/buttons and guarantees reverse-order cleanup. */
    static final class HeldInputs {
        interface Output {void key(int code,boolean down);void pointer(int flag,int wheel);}
        private final java.util.LinkedHashMap<Integer,Integer> keys=new java.util.LinkedHashMap<>(), buttons=new java.util.LinkedHashMap<>();
        private final Output output;
        HeldInputs(Output output){this.output=output;}
        boolean isEmpty(){return keys.isEmpty()&&buttons.isEmpty();}
        void key(int code,boolean down){change(keys,code,down,false);}
        void button(int button,boolean down){if(button>=1&&button<=3)change(buttons,button,down,true);}
        private void change(java.util.LinkedHashMap<Integer,Integer> counts,int code,boolean down,boolean pointer){
            int count=counts.containsKey(code)?counts.get(code):0;
            if(down){counts.put(code,count+1);if(count==0)emit(code,true,pointer);}
            else if(count>1)counts.put(code,count-1);else if(count==1){counts.remove(code);emit(code,false,pointer);}
        }
        private void emit(int code,boolean down,boolean pointer){if(pointer)output.pointer((code-1)*2+(down?1:2),0);else output.key(code,down);}
        void cancel(){
            ArrayList<Integer> copy=new ArrayList<>(buttons.keySet());buttons.clear();
            for(int i=copy.size()-1;i>=0;i--)emit(copy.get(i),false,true);
            copy=new ArrayList<>(keys.keySet());keys.clear();
            for(int i=copy.size()-1;i>=0;i--)emit(copy.get(i),false,false);
        }
    }
    // Four bits clockwise from up. Diagonal zones overlap; centre is a dead zone.
    static int directionMask(float x,float y){
        if(!Float.isFinite(x)||!Float.isFinite(y)||Math.hypot(x,y)<.20)return 0;
        double angle=Math.atan2(y,x),step=Math.PI/8;
        int mask=0;
        if(angle>=-7*step&&angle<=-step)mask|=1;
        if(angle>=-3*step&&angle<=3*step)mask|=2;
        if(angle>=step&&angle<=7*step)mask|=4;
        if(angle>=5*step||angle<=-5*step)mask|=8;
        return mask;
    }

    static final class Profile {
        final String id, name;
        final ArrayList<Entry> entries;
        Profile(String id, String name, List<Entry> entries) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.entries = new ArrayList<>(entries);
        }
    }

    private final SharedPreferences preferences;
    // Never hydrate this from preferences, including preferences written by older builds.
    private boolean sessionEnabled = false;
    RemoteKeyMappings(Context context) {
        preferences = context.getSharedPreferences("remote_key_mappings_v1", Context.MODE_PRIVATE);
    }
    void beginSession() { sessionEnabled = false; }
    boolean sessionEnabled() { return sessionEnabled; }
    void setSessionEnabled(boolean enabled) { sessionEnabled = enabled; }

    private static String os(String value) {
        String platform = RemoteShortcuts.platform(value);
        return platform.equals("unknown") ? "windows" : platform;
    }
    List<Profile> profiles(String platform) {
        String os = os(platform);
        ArrayList<Profile> all = readProfiles(os);
        if (all.isEmpty()) { all.add(defaultProfile(os)); writeProfiles(os, all); }
        return all;
    }
    Profile current(String platform) {
        String os = os(platform);
        List<Profile> all = profiles(os);
        String selected = preferences.getString("current_" + os, "");
        for (Profile profile : all) if (profile.id.equals(selected)) return profile;
        return all.get(0);
    }
    void select(String platform, String id) {
        String os = os(platform);
        for (Profile profile : profiles(os)) if (profile.id.equals(id)) {
            preferences.edit().putString("current_" + os, id).apply(); return;
        }
    }
    String saveProfile(String platform, String id, String name, List<Entry> entries) {
        String os = os(platform), clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > 64) return L10n.tr("请输入有效的方案名称");
        if (entries == null || entries.size() > MAX_ENTRIES) return L10n.tr("每个方案最多保存 32 个按键");
        ArrayList<Entry> valid = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry == null || entry.id.isEmpty() || entry.name.trim().isEmpty() || entry.name.length() > 64 || !entry.valid())
                return L10n.tr("请选择有效的按键与名称");
            if (Entry.KEY.equals(entry.kind) && os.equals("windows") && entry.key == 46 && contains(entry.modifiers, 17) && contains(entry.modifiers, 18))
                return L10n.tr("Ctrl + Alt + Delete 请使用系统安全选项");
            for (Entry old : valid) if (old.id.equals(entry.id)) return L10n.tr("按键标识重复");
            if(entry.chord()&&os.equals("windows")&&chordIsSas(entry.steps))return L10n.tr("Ctrl + Alt + Delete 请使用系统安全选项");
            if(entry.macro())for(Step step:entry.steps)if(Entry.KEY.equals(step.kind)&&os.equals("windows")&&step.key==46&&contains(step.modifiers,17)&&contains(step.modifiers,18))return L10n.tr("Ctrl + Alt + Delete 请使用系统安全选项");
            valid.add(new Entry(entry.id,entry.name.trim(),entry.kind,entry.key,entry.modifiers,entry.x,entry.y,entry.steps));
        }
        ArrayList<Profile> all = readProfiles(os);
        String profileId = id == null || id.isEmpty() ? "mapping-" + UUID.randomUUID() : id;
        int index = -1;
        for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(profileId)) index = i;
        if (index < 0 && all.size() >= MAX_PROFILES) return L10n.tr("最多保存 16 个操控方案");
        Profile profile = new Profile(profileId, clean, valid);
        if (index < 0) all.add(profile); else all.set(index, profile);
        writeProfiles(os, all);
        preferences.edit().putString("current_" + os, profileId).apply();
        return "";
    }
    void deleteProfile(String platform, String id) {
        String os = os(platform);
        ArrayList<Profile> all = readProfiles(os);
        if (all.size() <= 1) return;
        boolean selected = current(os).id.equals(id);
        all.removeIf(profile -> profile.id.equals(id));
        writeProfiles(os, all);
        if (selected) select(os, all.get(0).id);
    }
    static boolean validKey(int key) { return RemoteShortcuts.keys().contains(key)||(key>=96&&key<=111)||contains(new int[]{16,17,18,19,20,44,91,93,145,186,187,188,189,190,191,192,219,220,221,222},key); }
    static int[] normalize(int[] modifiers) {
        ArrayList<Integer> values = new ArrayList<>();
        if (modifiers != null) for (int modifier : MODIFIERS) if (contains(modifiers, modifier)) values.add(modifier);
        int[] result = new int[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = values.get(i);
        return result;
    }
    private static boolean contains(int[] values, int wanted) {
        for (int value : values) if (value == wanted) return true;
        return false;
    }
    private static float coordinate(float value) { return Float.isFinite(value) ? Math.max(0, Math.min(1, value)) : .5f; }
    private Profile defaultProfile(String os) {
        ArrayList<Entry> entries = new ArrayList<>();
        entries.add(new Entry("forward", "W", 87, new int[0], .19f, .57f));
        entries.add(new Entry("left", "A", 65, new int[0], .10f, .73f));
        entries.add(new Entry("back", "S", 83, new int[0], .19f, .88f));
        entries.add(new Entry("right", "D", 68, new int[0], .28f, .73f));
        entries.add(new Entry("jump", L10n.tr("跳跃"), 32, new int[0], .86f, .78f));
        entries.add(new Entry("escape", "Esc", 27, new int[0], .10f, .12f));
        return new Profile("default-" + os, L10n.tr("默认方案"), entries);
    }
    private ArrayList<Profile> readProfiles(String os) {
        ArrayList<Profile> result = new ArrayList<>();
        try {
            JSONArray profiles = new JSONArray(preferences.getString("profiles_" + os, "[]"));
            for (int i = 0; i < profiles.length() && result.size() < MAX_PROFILES; i++) {
                JSONObject object = profiles.optJSONObject(i); if (object == null) continue;
                String id = object.optString("id"), name = object.optString("name").trim();
                if (id.isEmpty() || name.isEmpty() || name.length() > 64) continue;
                ArrayList<Entry> entries = new ArrayList<>(); JSONArray array = object.optJSONArray("entries");
                if (array != null) for (int j = 0; j < array.length() && entries.size() < MAX_ENTRIES; j++) {
                    JSONObject item = array.optJSONObject(j); if (item == null) continue;
                    String entryId = item.optString("id"), entryName = item.optString("name").trim();
                    int key = item.optInt("key", 0); JSONArray mods = item.optJSONArray("modifiers");
                    int[] values = new int[mods == null ? 0 : Math.min(mods.length(), MODIFIERS.length)];
                    for (int k = 0; k < values.length; k++) values[k] = mods.optInt(k);
                    // Absence of kind is the v1 key-only schema; preserve those entries unchanged.
                    Entry entry=new Entry(entryId,entryName,item.optString("kind",Entry.KEY),key,values,(float)item.optDouble("x",.5),(float)item.optDouble("y",.5),item.has("steps")?parseSteps(item.getJSONArray("steps")):java.util.Collections.emptyList());
                    if (!entryId.isEmpty() && !entryName.isEmpty() && entryName.length() <= 64 && entry.valid()) entries.add(entry);
                }
                result.add(new Profile(id, name, entries));
            }
        } catch (Exception ignored) { }
        return result;
    }
    static JSONArray stepsJson(List<Step> steps) throws org.json.JSONException{
        JSONArray result=new JSONArray();for(Step step:steps){JSONArray mods=new JSONArray();for(int code:step.modifiers)mods.put(code);
            result.put(new JSONObject().put("kind",step.kind).put("key",step.key).put("modifiers",mods).put("hold_ms",step.holdMs).put("delay_ms",step.delayMs));}return result;
    }
    static List<Step> parseSteps(JSONArray array) throws org.json.JSONException{
        if(array.length()<1||array.length()>MAX_MACRO_STEPS)throw new org.json.JSONException("Macro requires 1–16 steps");
        ArrayList<Step> result=new ArrayList<>();
        for(int i=0;i<array.length();i++){JSONObject item=array.getJSONObject(i);only(item,"kind","key","modifiers","hold_ms","delay_ms");
            String kind=item.getString("kind");int key=integer(item,"key",0),hold=integer(item,"hold_ms",0),delay=integer(item,"delay_ms",0);int[] mods=readModifiers(item.optJSONArray("modifiers"));
            if(item.has("modifiers")&&!(item.get("modifiers") instanceof JSONArray))throw new org.json.JSONException("Invalid modifiers");
            if(!Entry.KEY.equals(kind)&&mods.length>0)throw new org.json.JSONException("Only key steps accept modifiers");
            Step step=new Step(kind,key,mods,hold,delay);if(!step.valid())throw new org.json.JSONException("Invalid macro step");result.add(step);
        }
        if(!validSteps(result))throw new org.json.JSONException("Macro duration exceeds limit");return result;
    }
    private static int integer(JSONObject object,String key,int fallback)throws org.json.JSONException{
        if(!object.has(key))return fallback;Object raw=object.get(key);if(!(raw instanceof Integer)&&!(raw instanceof Long))throw new org.json.JSONException("Expected integer: "+key);
        long value=((Number)raw).longValue();if(value<Integer.MIN_VALUE||value>Integer.MAX_VALUE)throw new org.json.JSONException("Integer out of range");return (int)value;
    }
    private static int[] readModifiers(JSONArray array)throws org.json.JSONException{
        if(array==null)return new int[0];if(array.length()>MODIFIERS.length)throw new org.json.JSONException("Too many modifiers");
        int[] values=new int[array.length()];for(int i=0;i<values.length;i++){Object raw=array.get(i);if(!(raw instanceof Integer)&&!(raw instanceof Long))throw new org.json.JSONException("Invalid modifier");long value=((Number)raw).longValue();if(value<Integer.MIN_VALUE||value>Integer.MAX_VALUE||!contains(MODIFIERS,(int)value))throw new org.json.JSONException("Unsupported modifier");values[i]=(int)value;for(int j=0;j<i;j++)if(values[j]==values[i])throw new org.json.JSONException("Duplicate modifier");}return values;
    }
    private static void only(JSONObject item,String... allowed)throws org.json.JSONException{
        java.util.HashSet<String> keys=new java.util.HashSet<>(java.util.Arrays.asList(allowed));java.util.Iterator<String> names=item.keys();while(names.hasNext())if(!keys.contains(names.next()))throw new org.json.JSONException("Unexpected scheme field");
    }
    /** Public-content interchange: an explicit allowlist, no account/server/credential fields. */
    String exportProfile(String platform,Profile profile){
        try{JSONArray entries=new JSONArray();for(Entry entry:profile.entries){JSONArray mods=new JSONArray();for(int code:entry.modifiers)mods.put(code);
            JSONObject item=new JSONObject().put("name",entry.name).put("kind",entry.kind).put("key",entry.key).put("modifiers",mods).put("x",entry.x).put("y",entry.y);if(entry.structured())item.put("steps",stepsJson(entry.steps));entries.put(item);}
            return new JSONObject().put("format","crossdesk-key-mapping").put("version",1).put("platform",os(platform)).put("name",profile.name).put("entries",entries).toString(2);
        }catch(org.json.JSONException error){return "";}
    }
    static Profile parseImport(String text,String platform)throws org.json.JSONException{
        if(text==null||text.length()>MAX_JSON_CHARS)throw new org.json.JSONException("Scheme is too large");
        JSONObject object=new JSONObject(text);only(object,"format","version","platform","name","entries");
        if(!"crossdesk-key-mapping".equals(object.getString("format"))||integer(object,"version",0)!=1||!os(platform).equals(object.getString("platform")))throw new org.json.JSONException("Unsupported scheme format or platform");
        String name=object.getString("name").trim();if(name.isEmpty()||name.length()>64)throw new org.json.JSONException("Invalid scheme name");
        JSONArray array=object.getJSONArray("entries");if(array.length()>MAX_ENTRIES)throw new org.json.JSONException("Too many entries");ArrayList<Entry> entries=new ArrayList<>();
        for(int i=0;i<array.length();i++){JSONObject item=array.getJSONObject(i);only(item,"name","kind","key","modifiers","x","y","steps");
            String title=item.getString("name").trim(),kind=item.getString("kind");if(title.isEmpty()||title.length()>64)throw new org.json.JSONException("Invalid entry name");
            Object rx=item.get("x"),ry=item.get("y");if(!(rx instanceof Number)||!(ry instanceof Number))throw new org.json.JSONException("Invalid coordinates");double x=((Number)rx).doubleValue(),y=((Number)ry).doubleValue();if(!Double.isFinite(x)||!Double.isFinite(y)||x<0||x>1||y<0||y>1)throw new org.json.JSONException("Coordinates out of range");
            int[] mods=readModifiers(item.optJSONArray("modifiers"));if(item.has("modifiers")&&!(item.get("modifiers") instanceof JSONArray))throw new org.json.JSONException("Invalid modifiers");
            if(!Entry.KEY.equals(kind)&&mods.length>0)throw new org.json.JSONException("Only keys accept modifiers");
            boolean structured=Entry.MACRO.equals(kind)||Entry.CHORD.equals(kind);
            List<Step> steps=structured?parseSteps(item.getJSONArray("steps")):java.util.Collections.emptyList();if(!structured&&item.has("steps"))throw new org.json.JSONException("Unexpected steps");
            if(Entry.CHORD.equals(kind)&&(!validChord(steps)||os(platform).equals("windows")&&chordIsSas(steps)))throw new org.json.JSONException("Invalid chord");
            Entry entry=new Entry("entry-"+UUID.randomUUID(),title,kind,integer(item,"key",0),mods,(float)x,(float)y,steps);if(!entry.valid())throw new org.json.JSONException("Unsupported mapping kind or key");
            if(os(platform).equals("windows")){if(Entry.KEY.equals(kind)&&entry.key==46&&contains(mods,17)&&contains(mods,18))throw new org.json.JSONException("Use system security options for Ctrl+Alt+Delete");for(Step step:steps)if(step.key==46&&contains(step.modifiers,17)&&contains(step.modifiers,18))throw new org.json.JSONException("Use system security options for Ctrl+Alt+Delete");}
            entries.add(entry);
        }
        return new Profile("mapping-"+UUID.randomUUID(),name,entries);
    }
    String importProfile(String platform,String text){try{Profile profile=parseImport(text,platform);return saveProfile(platform,profile.id,profile.name,profile.entries);}catch(Exception error){return L10n.tr("方案格式无效或超出限制，请检查 JSON、平台和按键。");}}

    private void writeProfiles(String os, List<Profile> all) {
        JSONArray profiles = new JSONArray();
        try {
            for (Profile profile : all) {
                JSONArray entries = new JSONArray();
                for (Entry entry : profile.entries) {
                    JSONArray modifiers = new JSONArray(); for (int modifier : entry.modifiers) modifiers.put(modifier);
                    JSONObject item=new JSONObject().put("id", entry.id).put("name", entry.name).put("kind",entry.kind).put("key", entry.key).put("modifiers", modifiers).put("x", entry.x).put("y", entry.y);
                    if(entry.structured())item.put("steps",stepsJson(entry.steps));entries.put(item);
                }
                profiles.put(new JSONObject().put("id", profile.id).put("name", profile.name).put("entries", entries));
            }
        } catch (Exception ignored) { return; }
        preferences.edit().putString("profiles_" + os, profiles.toString()).apply();
    }
}
