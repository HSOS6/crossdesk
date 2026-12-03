package cn.crossdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** Main-thread, one-credit PTY client owned by one NativeSession/transport epoch. */
final class TerminalSession {
    interface Sender { boolean send(JSONObject request); }
    final TerminalTranscript transcript=new TerminalTranscript();
    private final Sender sender;
    private long next=0x70000000L,pending,session,sent;
    private String operation="";
    private boolean closing,finished;
    private int columns=100,rows=30,appliedColumns,appliedRows;
    String status="正在检查远端 PTY v2 能力…";
    Runnable changed=()->{};
    TerminalSession(Sender sender){this.sender=sender;}
    boolean writable(){return !finished&&!closing&&session!=0&&pending==0&&"running".equals(status);}
    private static long integer(JSONObject value,String key){Object n=value.opt(key);return n instanceof Integer||n instanceof Long?((Number)n).longValue():-1;}
    void connected(long now){request("capabilities",null,now);}
    private boolean request(String op,byte[] bytes,long now){
        if(finished||pending!=0||next>=0xffffffffL)return false;
        try{
            long id=++next;JSONObject request=new JSONObject().put("type","automation").put("version",1).put("id",id);
            if(op.equals("capabilities"))request.put("method",op);
            else {
                if(op.equals("start"))session=id;
                if(session==0)return false;
                JSONObject args=new JSONObject().put("operation",op).put("session",session);
                if(op.equals("start")||op.equals("resize")){args.put("columns",columns).put("rows",rows);appliedColumns=columns;appliedRows=rows;}
                if(bytes!=null){JSONArray array=new JSONArray();for(byte b:bytes)array.put(b&255);args.put("bytes",array);}
                request.put("method","terminal_pty").put("arguments",args);
            }
            pending=id;sent=now;operation=op;
            if(!sender.send(request)){stop("发送失败；输入未重试");return false;}
            changed.run();return true;
        }catch(Exception error){stop("终端请求失败");return false;}
    }
    boolean input(String text,long now){byte[] bytes=text.getBytes(StandardCharsets.UTF_8);return bytes.length>0&&bytes.length<=16384&&writable()&&request("input",bytes,now);}
    void resize(int columns,int rows){this.columns=Math.max(2,Math.min(500,columns));this.rows=Math.max(2,Math.min(300,rows));}
    void tick(long now){
        if(finished)return;
        if(pending!=0){if(now-sent>5000){if(closing){stop("关闭未确认，请断开连接");}else{cancel(now);status="响应超时，正在关闭；输入不会重放";changed.run();}}return;}
        if(session!=0&&!closing)request(columns!=appliedColumns||rows!=appliedRows?"resize":"poll",null,now);
    }
    void cancel(long now){
        if(finished||closing)return;closing=true;pending=0;
        if(session==0){stop("已取消");return;}
        status="正在关闭终端…";request("close",null,now);
    }
    void disconnected(){stop("连接已结束");}
    private void stop(String message){finished=true;pending=0;status=message;changed.run();}
    void receive(JSONObject reply,long now){
        if(finished||pending==0||!"automation_result".equals(reply.optString("type"))||integer(reply,"version")!=1||integer(reply,"id")!=pending||!(reply.opt("ok") instanceof Boolean))return;
        if(!reply.optBoolean("ok")){
            Object error=reply.opt("error");if(!(error instanceof String)||((String)error).length()>256)return;
            String reason="VIEW_ONLY".equals(error)?"观看模式不能启动终端":"远端拒绝："+error;
            if(session!=0&&!closing){cancel(now);status=reason+"；正在关闭终端";changed.run();}
            else stop(reason);
            return;
        }
        JSONObject result=reply.optJSONObject("result");if(result==null)return;
        if(operation.equals("capabilities")){
            pending=0;if(integer(result,"terminal_pty_version")!=2){stop("远端不支持 PTY v2 或当前无交互用户会话");return;}
            status="正在启动终端…";request("start",null,now);return;
        }
        if(integer(result,"version")!=2||integer(result,"session")!=session||!Boolean.TRUE.equals(result.opt("accepted")))return;
        String state=result.optString("state","");if(!state.matches("starting|running|exited|closed|failed"))return;
        Object error=result.opt("error");long exit=integer(result,"exit_code");
        JSONArray array=result.optJSONArray("bytes");if(!(error instanceof String)||((String)error).length()>256||exit<0||exit>0xffffffffL||array==null||array.length()>16384)return;
        byte[] bytes=new byte[array.length()];for(int i=0;i<bytes.length;i++){Object n=array.opt(i);if(!(n instanceof Integer||n instanceof Long)||((Number)n).longValue()<0||((Number)n).longValue()>255)return;bytes[i]=(byte)((Number)n).intValue();}
        transcript.append(bytes);pending=0;status=state;
        if(operation.equals("close")||state.equals("exited")||state.equals("closed")||state.equals("failed")){
            finished=true;closing=true;status=operation.equals("close")?"终端已关闭":"终端 "+state+" · exit="+exit+(error.equals("")?"":" · "+error);
        }
        changed.run();
    }
}
