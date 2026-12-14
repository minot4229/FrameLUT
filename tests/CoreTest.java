package studio.framelut;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public class CoreTest {
    static void check(boolean condition,String explanation){if(!condition)throw new AssertionError(explanation);}
    static String expect(BufferedReader reader,int code)throws Exception{
        String line=reader.readLine();check(line!=null&&line.startsWith(String.valueOf(code)),code+" expected, got "+line);return line;
    }
    static Look cube(String data)throws Exception{
        return Look.read("test","test",new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)));
    }
    static void lutTest()throws Exception{
        String plain="\ufeffTITLE \"Identity\"\nLUT_3D_SIZE 2\n# red fastest\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n";
        int[] colors={0xff000000,0xffffffff,0xff00ff00,0xffff0000,0xff3475ca};
        int[] orig=colors.clone();cube(plain).apply(colors,colors.length);
        check(Arrays.equals(orig,colors),"identity and interpolation");
        int[] p={0xff4080c0};
        cube(plain.replace("LUT_3D_SIZE","DOMAIN_MIN .25 .25 .25\nDOMAIN_MAX .75 .75 .75\nLUT_3D_SIZE")).apply(p,1);
        check((p[0]&255)==255&&(p[0]>>16&255)<=1,"input range");
        for(String invalid:new String[]{plain.substring(0,plain.length()-7),plain+"0 0 0",plain.replace("1 1 1","0 NaN 1"),"LUT_1D_SIZE 8\n","LUT_3D_SIZE 2000000"}){
            try{cube(invalid);throw new AssertionError("bad input accepted");}catch(IOException expected){}
        }
        System.out.println("PASS: 3D LUT interpolation, domain, malformed files");
    }
    // A fresh connection ensures a prior authenticated session cannot mask a credential change.
    static void expectLogin(PhotoFtp receiver,String password,int expectedCode)throws Exception{
        try(Socket socket=new Socket("127.0.0.1",receiver.port())){
            socket.setSoTimeout(5000);
            BufferedReader read=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.UTF_8));
            PrintWriter send=new PrintWriter(socket.getOutputStream(),true);
            expect(read,220);
            send.println("USER sony");expect(read,331);
            send.println("PASS "+password);expect(read,expectedCode);
            send.println("QUIT");expect(read,221);
        }
    }
    static void testPin(PhotoFtp receiver,String original)throws Exception{
        String first="012345",second="987654321098";
        expectLogin(receiver,first,530);
        expectLogin(receiver,"",530);
        expectLogin(receiver,original,230);
        for(String invalid:new String[]{"12345","1234567890123","12345a","12 3456","+123456"}){
            try{
                receiver.setPin(invalid);
                throw new AssertionError("invalid PIN accepted: "+invalid);
            }catch(IllegalArgumentException expected){}
        }
        receiver.setPin(first);
        expectLogin(receiver,first,230);
        expectLogin(receiver,original,230);
        expectLogin(receiver,second,530);
        receiver.setPin(second);
        expectLogin(receiver,first,530);
        expectLogin(receiver,second,230);
        expectLogin(receiver,original,230);
        receiver.setPin("");
        expectLogin(receiver,second,530);
        expectLogin(receiver,"",530);
        expectLogin(receiver,original,230);
        System.out.println("PASS: optional PIN validation, enable, rotate, disable and original password");
    }
    static void testPassword(PhotoFtp receiver,String original)throws Exception{
        String digit="7",symbols=" A!@# 12~ ",pin="000042";
        char[] chars=new char[64];
        Arrays.fill(chars,'Z');
        String longest=new String(chars);
        try{
            receiver.setPassword(digit);
            expectLogin(receiver,original,530);
            expectLogin(receiver,digit,230);

            receiver.setPin(pin);
            expectLogin(receiver,digit,230);
            receiver.setPassword(symbols);
            expectLogin(receiver,digit,530);
            expectLogin(receiver,pin,230);
            expectLogin(receiver,symbols.trim(),530);
            expectLogin(receiver,symbols,230);

            receiver.setPassword(longest);
            expectLogin(receiver,symbols,530);
            expectLogin(receiver,pin,230);
            receiver.setPin("");
            expectLogin(receiver,pin,530);
            expectLogin(receiver,longest,230);
            for(String invalid:new String[]{null,"","   ",longest+"X","a\tb","a\rb","a\nb","a\u007fb","caf\u00e9"}){
                try{
                    receiver.setPassword(invalid);
                    throw new AssertionError("invalid primary password accepted");
                }catch(IllegalArgumentException expected){}
                expectLogin(receiver,longest,230);
            }
        }finally{
            receiver.setPin("");
            receiver.setPassword(original);
        }
        expectLogin(receiver,longest,530);
        expectLogin(receiver,original,230);
        System.out.println("PASS: primary password rotation, printable ASCII boundaries, PIN independence and restoration");
    }
    static void testServer()throws Exception{
        File dir=Files.createTempDirectory("framelut-test-").toFile();
        AtomicInteger count=new AtomicInteger();
        String password=UUID.randomUUID().toString();
        PhotoFtp.Listener events=new PhotoFtp.Listener(){
            public boolean publish(File part,String name)throws IOException{
                check(part.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile()),"unexpected path");
                check(name.equals("photo.JPG"),"leaf name");
                count.incrementAndGet();return true;
            }
            public void connections(int n){}
            public void problem(String s){}
        };
        try(PhotoFtp receiver=new PhotoFtp(dir,0,password,events,InetAddress.getByName("127.0.0.1"))){
            receiver.start();
            testPin(receiver,password);
            testPassword(receiver,password);
            try(Socket ctrl=new Socket("127.0.0.1",receiver.port())){
                ctrl.setSoTimeout(5000);
                BufferedReader read=new BufferedReader(new InputStreamReader(ctrl.getInputStream(),"UTF-8"));
                PrintWriter send=new PrintWriter(ctrl.getOutputStream(),true);
                expect(read,220);
                send.println("PASV");expect(read,530);
                send.println("USER sony");expect(read,331);send.println("PASS bad");expect(read,530);
                send.println("USER sony");expect(read,331);send.println("PASS "+password);expect(read,230);
                send.println("RETR private.key");expect(read,502);
                for(int i=0;i<32;i++){
                    send.println(i%2==0?"PASV":"EPSV");
                    String reply=expect(read,i%2==0?227:229);
                    String info=reply.substring(reply.indexOf('(')+1,reply.indexOf(')'));
                    int port;
                    if(i%2==0){String[] v=info.split(",");port=Integer.parseInt(v[4])*256+Integer.parseInt(v[5]);}
                    else port=Integer.parseInt(info.replace("|",""));
                    try(Socket data=new Socket("127.0.0.1",port)){
                        send.println("STOR ../subdir/photo.JPG");expect(read,150);
                        if(i>1)data.getOutputStream().write(new byte[]{-1,-40,0,1,2,-1,-39});
                        else if(i==1)data.getOutputStream().write(new byte[]{-1,-40,0,1,2});
                    }
                    expect(read,i>1?226:550);
                }
                send.println("QUIT");expect(read,221);
            }
            check(count.get()==30,"wrong count");
            check(dir.list().length==0,"part files leaked");
            System.out.println("PASS: auth, write-only, PASV/EPSV, incomplete uploads, 30 frame burst");
        }finally{Files.deleteIfExists(dir.toPath());}
    }
    public static void main(String[] args)throws Exception{lutTest();testServer();}
}
