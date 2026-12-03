package cn.crossdesk.mobile;
import org.json.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class TerminalTest {
    static void check(boolean value){if(!value)throw new AssertionError();}
    static JSONObject reply(JSONObject request,JSONObject result){return new JSONObject().put("type","automation_result").put("version",1).put("id",request.opt("id")).put("ok",true).put("result",result);}
    static JSONObject result(long session,String state,JSONArray bytes){return new JSONObject().put("version",2).put("session",session).put("accepted",true).put("state",state).put("bytes",bytes).put("exit_code",0).put("error","");}
    static long id(JSONObject request){return ((Number)request.opt("id")).longValue();}
    static void transcript(){
        TerminalTranscript t=new TerminalTranscript();byte[] utf="中文😀".getBytes(StandardCharsets.UTF_8);
        for(byte b:utf)t.append(new byte[]{b});check(t.text().equals("中文😀"));
        t.append("\rOK\u001b[31m!\u001b[0m\n".getBytes(StandardCharsets.UTF_8));check(t.text().startsWith("OK!"));check(!t.unsupported);
        t.append("a\u001b]0;hidden".getBytes(StandardCharsets.UTF_8));t.append("\u001b\\b\u001b[2Jc".getBytes(StandardCharsets.UTF_8));check(t.text().endsWith("abc"));check(t.unsupported);
        for(int i=0;i<10000;i++)t.append("0123456789\n".getBytes(StandardCharsets.UTF_8));check(t.text().length()<=TerminalTranscript.LIMIT);
        TerminalTranscript longLine=new TerminalTranscript();for(int i=0;i<10;i++)longLine.append(new byte[16384]);
        longLine.append("x".repeat(16384).getBytes(StandardCharsets.UTF_8));check(longLine.text().length()==TerminalTranscript.LINE_LIMIT);
        TerminalTranscript malformed=new TerminalTranscript();malformed.append(new byte[]{(byte)0xff,'x'});check(malformed.text().equals("\ufffdx"));
    }
    static void state(){
        List<JSONObject> requests=new ArrayList<>();TerminalSession s=new TerminalSession(r->{requests.add(r);return true;});
        s.connected(0);check(requests.size()==1);JSONObject capabilities=requests.get(0);
        s.receive(reply(capabilities,new JSONObject().put("terminal_pty_version",2)),1);check(requests.size()==2);
        JSONObject start=requests.get(1);long session=id(start);
        s.receive(reply(start,result(session+1,"running",new JSONArray().put(65))),2);check(!s.writable());check(s.transcript.text().isEmpty());
        s.receive(reply(start,result(session,"running",new JSONArray().put(65.0))),2);check(!s.writable());
        s.receive(reply(start,result(session,"running",new JSONArray().put(65))),2);check(s.writable());check(s.transcript.text().equals("A"));
        check(s.input("中文\r",3));check(!s.input("duplicate",4));JSONObject input=requests.get(2);
        check(id(input)>id(start));s.tick(4);check(requests.size()==3);
        s.cancel(5);JSONObject close=requests.get(3);check(id(close)>id(input));
        s.receive(reply(input,result(session,"running",new JSONArray().put(66))),6);check(s.transcript.text().equals("A"));
        // The host's asynchronous Stop can race its first Poll and still report running.
        // A successful close request is nevertheless terminal and must never poll again.
        s.receive(reply(close,result(session,"running",new JSONArray())),7);s.tick(10000);check(requests.size()==4);check(!s.writable());check(s.status.equals("终端已关闭"));
        // A new transport owns a new object; the ended object's callback cannot mutate it.
        TerminalSession next=new TerminalSession(r->true);s.receive(reply(input,result(session,"running",new JSONArray().put(90))),8);check(next.transcript.text().isEmpty());
    }
    static void timeoutAndResize(){
        List<JSONObject> requests=new ArrayList<>();TerminalSession s=new TerminalSession(r->{requests.add(r);return true;});s.connected(0);
        s.receive(reply(requests.get(0),new JSONObject().put("terminal_pty_version",2)),1);JSONObject start=requests.get(1);long session=id(start);
        s.receive(reply(start,result(session,"running",new JSONArray())),2);s.resize(999,1);s.tick(3);
        JSONObject resize=requests.get(2);check(resize.optJSONObject("arguments").opt("columns").equals(500));check(resize.optJSONObject("arguments").opt("rows").equals(2));
        s.receive(reply(resize,result(session,"running",new JSONArray())),4);check(s.input("once",5));
        s.tick(5006);check(requests.size()==5);check(requests.get(4).optJSONObject("arguments").optString("operation").equals("close"));s.tick(10007);check(requests.size()==5);check(!s.writable());
        List<JSONObject> cancelled=new ArrayList<>();TerminalSession c=new TerminalSession(r->{cancelled.add(r);return true;});c.connected(0);c.cancel(1);c.receive(reply(cancelled.get(0),new JSONObject().put("terminal_pty_version",2)),2);check(cancelled.size()==1);
        TerminalSession denied=new TerminalSession(r->false);denied.connected(0);check(denied.status.contains("发送失败"));
        List<JSONObject> rejected=new ArrayList<>();TerminalSession r=new TerminalSession(q->{rejected.add(q);return true;});r.connected(0);
        r.receive(reply(rejected.get(0),new JSONObject().put("terminal_pty_version",2)),1);JSONObject rs=rejected.get(1);
        r.receive(reply(rs,result(id(rs),"running",new JSONArray())),2);r.input("one",3);
        r.receive(new JSONObject().put("type","automation_result").put("version",1).put("id",id(rejected.get(2))).put("ok",false).put("error","INPUT_REJECTED"),4);
        check(rejected.size()==4);check(rejected.get(3).optJSONObject("arguments").optString("operation").equals("close"));check(!r.writable());
        List<JSONObject> refused=new ArrayList<>();TerminalSession v=new TerminalSession(q->{refused.add(q);return true;});v.connected(0);
        v.receive(new JSONObject().put("type","automation_result").put("version",1).put("id",id(refused.get(0))).put("ok",false).put("error","VIEW_ONLY"),1);
        check(refused.size()==1);check(v.status.equals("观看模式不能启动终端"));
    }
    public static void main(String[] args){transcript();state();timeoutAndResize();System.out.println("TerminalTest: all assertions passed (host object-builder shim; no JSON parsing)");}
}
