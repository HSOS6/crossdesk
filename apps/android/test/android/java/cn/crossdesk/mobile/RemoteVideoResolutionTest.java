package cn.crossdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class RemoteVideoResolutionTest {
    @Test public void fourKDesktopModeIsOfferedOnlyWhenHostReportsItAndRequestUsesThatMode() throws Exception {
        RemoteDisplayResolutions resolutions=new RemoteDisplayResolutions();
        JSONObject mode1080=new JSONObject().put("width",1920).put("height",1080);
        JSONObject mode4k=new JSONObject().put("width",3840).put("height",2160);
        JSONObject display=new JSONObject().put("display_id",0).put("display_key","display-0")
                .put("width",1920).put("height",1080).put("modes",new JSONArray().put(mode1080).put(mode4k));
        resolutions.receive(new JSONObject().put("type",3).put("host_info",new JSONObject()
                .put("display_resolutions",new JSONArray().put(display))));
        RemoteDisplayResolutions.Display remote=resolutions.display(0);
        assertNotNull(remote);
        assertTrue(remote.supports(new RemoteDisplayResolutions.Mode(3840,2160)));
        RemoteDisplayResolutions.Request request=resolutions.begin(0,new RemoteDisplayResolutions.Mode(3840,2160));
        assertNotNull(request);
        assertEquals(3840,request.mode.width);
        assertEquals(2160,request.mode.height);
        assertNull(resolutions.begin(0,new RemoteDisplayResolutions.Mode(7680,4320)));
    }
}
