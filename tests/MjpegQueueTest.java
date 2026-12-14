package studio.framelut;

import java.util.concurrent.*;

public class MjpegQueueTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        MjpegQueue q=new MjpegQueue();
        byte[] a=new byte[32],b=q.offer(a,20);
        MjpegQueue.Frame first=q.take();
        check(first.data==a&&first.length==20&&first.sequence==1&&b!=a);
        byte[] c=q.offer(b,23);
        MjpegQueue.Frame second=q.take();
        check(second.data==b&&c!=a&&c!=b);
        byte[] d=q.offer(c,21);
        check(d!=a&&d!=b&&d!=c);
        for(int i=0;i<200;i++){
            d[0]=(byte)i;
            d=q.offer(d,22);
            check(d!=a&&d!=b);
        }
        MjpegQueue.Frame last=q.take();
        check(last.sequence==203&&last.data[0]==(byte)199&&last.length==22);
        q.release(second);
        check(q.offer(d,25)==b);
        check(q.take().data==d);
        q.release(first);q.release(last);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            Future<MjpegQueue.Frame> waiter=pool.submit(q::take),other=pool.submit(q::take);
            q.close();
            check(waiter.get(1,TimeUnit.SECONDS)==null&&other.get(1,TimeUnit.SECONDS)==null);
            check(q.offer(a,1)==a&&q.take()==null);
        }finally{pool.shutdownNow();}
        System.out.println("PASS: latest MJPEG frame, in-flight isolation, buffer reuse and worker shutdown");
    }
}
