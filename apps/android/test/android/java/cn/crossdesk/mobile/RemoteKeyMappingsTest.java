package cn.crossdesk.mobile;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Arrays;
import java.util.UUID;
import static org.junit.Assert.*;

/** Store tests use a unique preference namespace and do not change a user's saved schemes. */
@RunWith(AndroidJUnit4.class)
public class RemoteKeyMappingsTest {
    private Context target, isolated;
    private SharedPreferences preferences;
    private String prefix;

    @Before public void prepare() {
        target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        prefix = "mapping-test-" + UUID.randomUUID();
        isolated = new ContextWrapper(target) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return target.getSharedPreferences(prefix + "-" + name, mode);
            }
        };
        preferences = isolated.getSharedPreferences("remote_key_mappings_v1", Context.MODE_PRIVATE);
    }

    @After public void cleanup() {
        target.deleteSharedPreferences(prefix + "-remote_key_mappings_v1");
    }

    @Test public void newStoreIgnoresLegacyTrueEnabledPreferences() {
        assertTrue(preferences.edit().putBoolean("enabled", true)
                .putBoolean("sessionEnabled", true)
                .putBoolean("mappingEnabled", true)
                .putBoolean("keyMappingEnabled", true).commit());
        RemoteKeyMappings state = new RemoteKeyMappings(isolated);
        assertFalse("A new connection must not hydrate an enabled flag", state.sessionEnabled());
        state.setSessionEnabled(true);
        assertTrue(state.sessionEnabled());
        RemoteKeyMappings recreated = new RemoteKeyMappings(isolated);
        assertFalse("Even a previous enabled session must not enable another store", recreated.sessionEnabled());
        assertTrue("Legacy values may exist but must not control the new session", preferences.getBoolean("enabled", false));
    }

    @Test public void beginSessionAlwaysDisablesMappingWithoutDeletingSchemes() {
        RemoteKeyMappings state = new RemoteKeyMappings(isolated);
        RemoteKeyMappings.Entry entry = new RemoteKeyMappings.Entry("forward", "Forward", 87, new int[0], .23f, .64f);
        assertEquals("", state.saveProfile("windows", "test-profile", "Saved layout", Arrays.asList(entry)));
        state.setSessionEnabled(true);
        assertTrue(state.sessionEnabled());
        state.beginSession();
        assertFalse("Every session must begin with mapping disabled", state.sessionEnabled());
        assertEquals("test-profile", state.current("windows").id);
        assertEquals("Saved layout", state.current("windows").name);
        assertEquals(1, state.current("windows").entries.size());
        state.setSessionEnabled(true);
        state.beginSession();
        assertFalse("Reset must also work for a reused store instance", state.sessionEnabled());
    }

    @Test public void schemeSelectionKeysModifiersAndPositionPersistButEnablementDoesNot() {
        RemoteKeyMappings state = new RemoteKeyMappings(isolated);
        RemoteKeyMappings.Entry single = new RemoteKeyMappings.Entry("forward", "Forward", 87, new int[0], .19f, .57f);
        RemoteKeyMappings.Entry combo = new RemoteKeyMappings.Entry("save", "Save", 83, new int[]{91, 17, 17}, .86f, .78f);
        assertEquals("", state.saveProfile("windows", "first", "First", Arrays.asList(single)));
        assertEquals("", state.saveProfile("windows", "second", "Second", Arrays.asList(single, combo)));
        state.select("windows", "first");
        state.select("windows", "second");
        state.setSessionEnabled(true);

        RemoteKeyMappings recreated = new RemoteKeyMappings(isolated);
        assertFalse(recreated.sessionEnabled());
        RemoteKeyMappings.Profile restored = recreated.current("windows");
        assertEquals("second", restored.id);
        assertEquals("Second", restored.name);
        assertEquals(2, restored.entries.size());
        assertEquals(87, restored.entries.get(0).key);
        assertArrayEquals(new int[0], restored.entries.get(0).modifiers);
        RemoteKeyMappings.Entry restoredCombo = restored.entries.get(1);
        assertEquals("save", restoredCombo.id);
        assertEquals("Save", restoredCombo.name);
        assertEquals(83, restoredCombo.key);
        assertArrayEquals(new int[]{17, 91}, restoredCombo.modifiers);
        assertEquals(.86f, restoredCombo.x, .00001f);
        assertEquals(.78f, restoredCombo.y, .00001f);
    }

    @Test public void oldKeyOnlySchemaStillLoadsWithoutKind(){
        assertTrue(preferences.edit().putString("profiles_windows","[{\"id\":\"legacy\",\"name\":\"Legacy\",\"entries\":[{\"id\":\"save\",\"name\":\"Save\",\"key\":83,\"modifiers\":[17],\"x\":0.2,\"y\":0.8}]}]").commit());
        RemoteKeyMappings.Entry restored=new RemoteKeyMappings(isolated).current("windows").entries.get(0);
        assertEquals(RemoteKeyMappings.Entry.KEY,restored.kind);assertEquals(83,restored.key);assertArrayEquals(new int[]{17},restored.modifiers);assertEquals(.2f,restored.x,.00001f);
    }
    @Test public void pointerAndJoystickKindsPersistWithoutChangingPositions(){
        RemoteKeyMappings state=new RemoteKeyMappings(isolated);
        RemoteKeyMappings.Entry mouse=new RemoteKeyMappings.Entry("mouse","Right","mouse",2,new int[]{17},.8f,.6f);
        RemoteKeyMappings.Entry scroll=new RemoteKeyMappings.Entry("wheel","Down","scroll",-1,new int[0],.7f,.6f);
        RemoteKeyMappings.Entry stick=new RemoteKeyMappings.Entry("stick","Move","joystick_wasd",0,new int[0],.2f,.7f);
        assertEquals("",state.saveProfile("windows","extended","Extended",Arrays.asList(mouse,scroll,stick)));
        RemoteKeyMappings.Profile restored=new RemoteKeyMappings(isolated).current("windows");
        assertEquals("mouse",restored.entries.get(0).kind);assertEquals(2,restored.entries.get(0).key);assertArrayEquals(new int[0],restored.entries.get(0).modifiers);
        assertEquals(-1,restored.entries.get(1).key);assertTrue(restored.entries.get(2).joystick());assertArrayEquals(new int[]{87,68,83,65},restored.entries.get(2).directions());
        assertEquals("joystick_wasd",restored.entries.get(2).at(.3f,.4f).kind);assertFalse(new RemoteKeyMappings(isolated).sessionEnabled());
    }
    @Test public void heldInputsOverlapAndCancelWithoutStuckKeysOrMouseButtons(){
        java.util.ArrayList<String> sent=new java.util.ArrayList<>();
        RemoteKeyMappings.HeldInputs held=new RemoteKeyMappings.HeldInputs(new RemoteKeyMappings.HeldInputs.Output(){public void key(int code,boolean down){sent.add("k"+code+":"+down);}public void pointer(int flag,int wheel){sent.add("p"+flag+":"+wheel);}});
        held.key(17,true);held.key(17,true);held.key(87,true);held.button(1,true);held.button(1,true);held.button(3,true);
        held.key(17,false);held.button(1,false);assertEquals(Arrays.asList("k17:true","k87:true","p1:0","p5:0"),sent);
        held.cancel();assertEquals(Arrays.asList("k17:true","k87:true","p1:0","p5:0","p6:0","p2:0","k87:false","k17:false"),sent);assertTrue(held.isEmpty());
        held.cancel();held.key(17,false);held.button(1,false);assertEquals(8,sent.size());
    }
    @Test public void joystickDirectionsIncludeDiagonalAndCentreDeadzone(){
        assertEquals(0,RemoteKeyMappings.directionMask(.1f,.1f));assertEquals(1,RemoteKeyMappings.directionMask(0,-1));assertEquals(3,RemoteKeyMappings.directionMask(1,-1));assertEquals(6,RemoteKeyMappings.directionMask(1,1));assertEquals(12,RemoteKeyMappings.directionMask(-1,1));assertEquals(9,RemoteKeyMappings.directionMask(-1,-1));
    }

    @Test public void publicSchemeRoundTripPreservesMacrosButNeverEnablement() throws Exception {
        RemoteKeyMappings store=new RemoteKeyMappings(isolated);
        RemoteKeyMappings.Step step=new RemoteKeyMappings.Step("key",65,new int[]{17},80,100);
        RemoteKeyMappings.Entry macro=new RemoteKeyMappings.Entry("macro","Macro","macro",0,new int[0],.2f,.8f,Arrays.asList(step));
        assertEquals("",store.saveProfile("windows","macros","Macros",Arrays.asList(macro)));
        String json=store.exportProfile("windows",store.current("windows"));
        assertFalse(json.contains("password"));assertFalse(json.contains("sessionEnabled"));
        RemoteKeyMappings.Profile imported=RemoteKeyMappings.parseImport(json,"windows");
        assertNotEquals("macros",imported.id);assertEquals(1,imported.entries.get(0).steps.size());
        assertEquals(80,imported.entries.get(0).steps.get(0).holdMs);
        assertEquals("",store.importProfile("windows",json));assertFalse(new RemoteKeyMappings(isolated).sessionEnabled());
    }
    @Test public void importsRejectUnknownSecretsInvalidPlatformCoordinatesAndUnboundedMacros() throws Exception {
        RemoteKeyMappings store=new RemoteKeyMappings(isolated);String json=store.exportProfile("windows",store.current("windows"));
        org.json.JSONObject base=new org.json.JSONObject(json);base.put("password","not-allowed");assertImportFails(base.toString());
        base=new org.json.JSONObject(json);base.put("platform","linux");assertImportFails(base.toString());
        base=new org.json.JSONObject(json);base.getJSONArray("entries").getJSONObject(0).put("x",2);assertImportFails(base.toString());
        assertStepsFail("[{\"kind\":\"shell\",\"key\":65}]");assertStepsFail("[{\"kind\":\"key\",\"key\":65,\"modifiers\":\"17\"}]");
        assertStepsFail("[{\"kind\":\"key\",\"key\":65,\"hold_ms\":2001}]");
        org.json.JSONArray tooMany=new org.json.JSONArray();for(int i=0;i<17;i++)tooMany.put(new org.json.JSONObject().put("kind","delay").put("delay_ms",10));assertStepsFail(tooMany.toString());
        assertFalse(new RemoteKeyMappings.Step("mouse",1,new int[]{17},80,0).valid());
    }
    private void assertImportFails(String json){try{RemoteKeyMappings.parseImport(json,"windows");fail("Import accepted invalid data");}catch(org.json.JSONException expected){}}
    private void assertStepsFail(String json)throws Exception{try{RemoteKeyMappings.parseSteps(new org.json.JSONArray(json));fail("Accepted invalid macro");}catch(org.json.JSONException expected){}}
    @Test public void macroSequencerCancelsAndReleasesOnlyOwnOverlappingInputs(){
        java.util.ArrayList<String> sent=new java.util.ArrayList<>();java.util.ArrayList<Runnable> scheduled=new java.util.ArrayList<>();
        RemoteKeyMappings.HeldInputs.Output output=new RemoteKeyMappings.HeldInputs.Output(){public void key(int code,boolean down){sent.add("k"+code+":"+down);}public void pointer(int flag,int wheel){sent.add("p"+flag+":"+wheel);}};
        RemoteKeyMappings.HeldInputs held=new RemoteKeyMappings.HeldInputs(output);RemoteKeyMappings.MacroRunner runner=new RemoteKeyMappings.MacroRunner(held,output,new RemoteKeyMappings.MacroRunner.Scheduler(){public void post(Runnable task,long delay){scheduled.add(task);}public void remove(Runnable task){scheduled.remove(task);}});
        held.key(17,true);assertTrue(runner.start(Arrays.asList(new RemoteKeyMappings.Step("key",65,new int[]{17},100,20),new RemoteKeyMappings.Step("mouse",2,new int[0],100,0))));
        assertEquals(Arrays.asList("k17:true","k65:true"),sent);scheduled.remove(0).run();assertEquals("k65:false",sent.get(sent.size()-1));scheduled.remove(0).run();assertEquals("p3:0",sent.get(sent.size()-1));
        runner.cancel();assertFalse(runner.isRunning());assertTrue(scheduled.isEmpty());assertEquals("p4:0",sent.get(sent.size()-1));held.key(17,false);assertEquals("k17:false",sent.get(sent.size()-1));assertTrue(held.isEmpty());
        assertTrue(runner.start(Arrays.asList(new RemoteKeyMappings.Step("scroll",1,new int[0],0,0))));while(!scheduled.isEmpty())scheduled.remove(0).run();assertFalse(runner.isRunning());assertTrue(held.isEmpty());
    }

    @Test public void cancelledMacroCallbacksCannotReleaseRestartedMacro(){
        java.util.ArrayList<String> sent=new java.util.ArrayList<>();java.util.ArrayList<Runnable> scheduled=new java.util.ArrayList<>();
        RemoteKeyMappings.HeldInputs.Output output=new RemoteKeyMappings.HeldInputs.Output(){public void key(int code,boolean down){sent.add("k"+code+":"+down);}public void pointer(int flag,int wheel){}};
        RemoteKeyMappings.HeldInputs held=new RemoteKeyMappings.HeldInputs(output);
        RemoteKeyMappings.MacroRunner runner=new RemoteKeyMappings.MacroRunner(held,output,new RemoteKeyMappings.MacroRunner.Scheduler(){public void post(Runnable task,long delay){scheduled.add(task);}public void remove(Runnable task){scheduled.remove(task);}});
        runner.start(Arrays.asList(new RemoteKeyMappings.Step("key",65,new int[0],100,0)));Runnable stale=scheduled.get(0);runner.cancel();
        runner.start(Arrays.asList(new RemoteKeyMappings.Step("key",87,new int[0],100,0)));int before=sent.size();stale.run();
        assertEquals(before,sent.size());assertTrue(runner.isRunning());assertFalse(held.isEmpty());runner.cancel();assertTrue(held.isEmpty());
        assertEquals("k87:false",sent.get(sent.size()-1));
    }

    @Test public void normalizedLayoutCoordinatesClampAndSurviveStoreRecreation() {
        RemoteKeyMappings state = new RemoteKeyMappings(isolated);
        RemoteKeyMappings.Entry normal = new RemoteKeyMappings.Entry("normal", "A", 65, new int[0], .125f, .875f);
        RemoteKeyMappings.Entry outside = new RemoteKeyMappings.Entry("outside", "S", 83, new int[0], -12f, 4f);
        RemoteKeyMappings.Entry nonFinite = new RemoteKeyMappings.Entry("invalid-position", "D", 68, new int[0], Float.NaN, Float.POSITIVE_INFINITY);
        assertEquals("", state.saveProfile("windows", "positions", "Positions", Arrays.asList(normal, outside, nonFinite)));
        RemoteKeyMappings.Profile restored = new RemoteKeyMappings(isolated).current("windows");
        assertEquals(.125f, restored.entries.get(0).x, .00001f);
        assertEquals(.875f, restored.entries.get(0).y, .00001f);
        assertEquals(0f, restored.entries.get(1).x, 0f);
        assertEquals(1f, restored.entries.get(1).y, 0f);
        assertEquals(.5f, restored.entries.get(2).x, 0f);
        assertEquals(.5f, restored.entries.get(2).y, 0f);
    }
}
