package cn.crossdesk.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public class VideoSettingsTest {
    private final RemoteVideoSettings.Values first=new RemoteVideoSettings.Values(1,30,2),second=new RemoteVideoSettings.Values(0,60,1);
    private void same(RemoteVideoSettings.Values expected,RemoteVideoSettings.Values actual){assertEquals(expected.quality,actual.quality);assertEquals(expected.frameRate,actual.frameRate);assertEquals(expected.preference,actual.preference);}

    @Test public void savedDefaultsOverrideAutomaticSelection(){
        RemoteVideoSettings state=new RemoteVideoSettings(2,1080,2,60);
        same(new RemoteVideoSettings.Values(2,60,2),state.selection);
        assertFalse(state.supported);
        state.setSupported(true);
        long request=state.begin(state.selection);
        assertTrue(request>0);
        state.receive(state.selection,request,true);
        same(new RemoteVideoSettings.Values(2,60,2),state.applied);
    }
    @Test public void invalidDefaultsFallBackToSafeAutomaticValues(){
        same(new RemoteVideoSettings.Values(0,30,1),new RemoteVideoSettings(99,1280,-1,90).selection);
        same(new RemoteVideoSettings.Values(1,30,1),new RemoteVideoSettings(1,2400,99,0).selection);
    }

    @Test public void savedHighFrameRateIsRestoredOnlyWhenHostAdvertisesCapability(){
        RemoteVideoSettings state=new RemoteVideoSettings(1,2400,2,144);
        same(new RemoteVideoSettings.Values(2,144,1),state.selection);
        state.setSupported(true,false);
        same(new RemoteVideoSettings.Values(2,60,1),state.selection);
        assertEquals(-1,state.begin(new RemoteVideoSettings.Values(2,144,1)));
        state.setSupported(true,true);
        long id=state.begin(new RemoteVideoSettings.Values(2,144,1));
        assertTrue(id>0);
        state.receive(new RemoteVideoSettings.Values(2,144,1),id,true);
        same(new RemoteVideoSettings.Values(2,144,1),state.applied);
    }

    @Test public void fourKQualitySelectionIsSentUnmodified(){
        RemoteVideoSettings state=new RemoteVideoSettings(1);
        state.setSupported(true,false);
        RemoteVideoSettings.Values request=new RemoteVideoSettings.Values(2,60,1);
        long id=state.begin(request);
        assertTrue(id>0);
        assertEquals(2,request.status(id,true).optJSONObject("video_settings").optInt("quality"));
        state.receive(request,id,true);
        same(request,state.applied);
    }
    @Test public void acknowledgementCommitsAndRejectionRollsBack(){
        RemoteVideoSettings state=new RemoteVideoSettings(1);state.setSupported(true);long id=state.begin(first);assertTrue(state.pending);same(new RemoteVideoSettings.Values(1,30,1),state.applied);
        state.receive(first,id,true);same(first,state.selection);assertFalse(state.pending);assertFalse(state.failed);state.expire(id);assertFalse(state.failed);
        id=state.begin(second);state.receive(second,id,false);same(first,state.selection);assertTrue(state.failed);state.begin(second);assertFalse(state.failed);
    }

    @Test public void timeoutLateReplyAndCapabilityLoss(){
        RemoteVideoSettings state=new RemoteVideoSettings(1);state.setSupported(true);long id=state.begin(first);state.expire(id);assertTrue(state.failed);same(new RemoteVideoSettings.Values(1,30,1),state.selection);
        state.receive(first,id,true);same(first,state.selection);assertFalse(state.failed);
        id=state.begin(second);state.setSupported(false);state.receive(second,id,true);state.expire(id);same(first,state.selection);assertFalse(state.failed);assertFalse(state.pending);
    }

    @Test public void acknowledgementCannotChangeRequestedQualityOrPreference(){
        RemoteVideoSettings state=new RemoteVideoSettings(1);state.setSupported(true);
        long id=state.begin(first);
        state.receive(second,id,true);
        assertTrue(state.pending);same(first,state.selection);
        same(new RemoteVideoSettings.Values(1,30,1),state.applied);
        state.receive(first,id,true);assertFalse(state.pending);same(first,state.applied);
    }

    @Test public void supersededReplyCannotCommitEarlierQuality(){
        RemoteVideoSettings state=new RemoteVideoSettings(1);state.setSupported(true);
        long old=state.begin(second),latest=state.begin(first);
        state.receive(second,old,true);assertTrue(state.pending);
        same(new RemoteVideoSettings.Values(1,30,1),state.applied);
        state.receive(first,latest,true);same(first,state.applied);
    }

    @Test public void highFrameRatesRequireHostCapability(){
        RemoteVideoSettings state=new RemoteVideoSettings(1);
        state.setSupported(true,false);
        assertEquals(-1,state.begin(new RemoteVideoSettings.Values(1,120,1)));
        assertEquals(-1,state.begin(new RemoteVideoSettings.Values(1,144,1)));
        state.setSupported(true,true);
        long request=state.begin(new RemoteVideoSettings.Values(1,120,1));
        assertTrue(request>0);
        state.receive(new RemoteVideoSettings.Values(1,120,1),request,true);
        same(new RemoteVideoSettings.Values(1,120,1),state.applied);
        request=state.begin(new RemoteVideoSettings.Values(1,144,1));
        assertTrue(request>0);
        state.receive(new RemoteVideoSettings.Values(1,144,1),request,true);
        same(new RemoteVideoSettings.Values(1,144,1),state.applied);
        state.setSupported(true,false);
        same(new RemoteVideoSettings.Values(1,60,1),state.applied);
        assertEquals(-1,state.begin(new RemoteVideoSettings.Values(1,120,1)));
        assertEquals(-1,state.begin(new RemoteVideoSettings.Values(1,144,1)));
        same(new RemoteVideoSettings.Values(1,60,1),state.selection);
        long stale=request;
        state.receive(new RemoteVideoSettings.Values(1,144,1),stale,true);
        same(new RemoteVideoSettings.Values(1,60,1),state.applied);
        assertFalse(RemoteVideoSettings.validFrameRate(90));
    }

    @Test public void matchingLateReplyUsesRequestSnapshotNotRolledBackSelection(){
        RemoteVideoSettings state=new RemoteVideoSettings(1);state.setSupported(true);
        long id=state.begin(second);state.expire(id);
        state.receive(first,id,true);assertTrue(state.failed);
        state.receive(second,id,true);same(second,state.applied);assertFalse(state.failed);
    }
}
