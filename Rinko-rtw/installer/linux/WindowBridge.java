package rinko;

import java.io.*;
import java.net.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import com.google.gson.JsonObject;
import static rinko.Mods.*;

// Only restores a running window. Never accepts commands, paths, downloads or install requests.
final class WindowBridge implements AutoCloseable {
    static final int PORT=Integer.parseInt(config.getProperty("port"));
    final ServerSocket server;
    final String version;
    final Consumer<String> restore;
    WindowBridge(String version,Consumer<String> restore) throws IOException {
        this.version=version;
        this.restore=restore;
        server=new ServerSocket(PORT,4,InetAddress.getByName("127.0.0.1"));
        Thread worker=new Thread(this::serve,"Rinko window requests");
        worker.setDaemon(true);worker.start();
    }
    void serve(){
        while(!server.isClosed())try(Socket peer=server.accept()){
            peer.setSoTimeout(1500);
            int code;
            try {code=request(peer.getInputStream());}catch(IOException|RuntimeException ignored){code=400;}
            String body=code==200?"rinko-setup-opened":"not-opened";
            String result="HTTP/1.1 "+code+(code==200?" OK":" Error")+"\r\nContent-Type: text/plain\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: "+body.length()+"\r\n\r\n"+body;
            peer.getOutputStream().write(result.getBytes(StandardCharsets.US_ASCII));
        }catch(IOException ignored){}
    }
    int request(InputStream stream) throws IOException {
        StringBuilder lines=new StringBuilder();
        long deadline=System.nanoTime()+2000000000L;
        while(lines.length()<4||!lines.substring(lines.length()-4).equals("\r\n\r\n")){
            int n=stream.read();
            if(n<0||n>127||lines.length()>=4096||System.nanoTime()>deadline)return 400;
            lines.append((char)n);
        }
        String[] header=lines.toString().split("\r\n");
        if(header.length==0||!header[0].equals("POST /v1/open-installer HTTP/1.1"))return 400;
        Map<String,String> fields=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for(int i=1;i<header.length;i++){
            int split=header[i].indexOf(':');
            if(split<1||fields.put(header[i].substring(0,split).trim(),header[i].substring(split+1).trim())!=null)return 400;
        }
        int size=Integer.parseInt(fields.getOrDefault("Content-Length","0"));
        if(size<2||size>256)return 400;
        byte[] data=new byte[size];
        new DataInputStream(stream).readFully(data);
        if(!("127.0.0.1:"+PORT).equals(fields.get("Host"))||!"1".equals(fields.get("X-Rinko-Bridge"))
            ||!"application/json".equals(fields.get("Content-Type"))||fields.containsKey("Origin")||
            fields.containsKey("Sec-Fetch-Site")||fields.containsKey("Transfer-Encoding"))return 400;
        JsonObject obj=json(data);
        String palette=text(obj,"colors");
        if(!palette.isEmpty()&&!palette.matches("R1\\|[LD](\\|[0-9A-Fa-f]{6}){12}"))return 400;
        if(!version.equals(text(obj,"version")))return 409;
        if(!"true".equals(text(obj,"check_only")))SwingUtilities.invokeLater(()->restore.accept(palette));
        return 200;
    }
    public void close() throws IOException {server.close();}
}
