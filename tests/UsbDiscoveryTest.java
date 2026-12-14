package studio.framelut;

import static studio.framelut.UsbDiscovery.State.*;
import static studio.framelut.UsbDiscovery.Target.*;

public class UsbDiscoveryTest {
    static void check(boolean condition){if(!condition)throw new AssertionError();}

    public static void main(String[] args){
        UsbDiscovery probe=new UsbDiscovery();
        check(probe.sample(0,false,null,null,0)==UNAVAILABLE);
        check(probe.sample(0,true,null,null,0)==UNKNOWN);
        check(probe.sample(0,true,null,false,0)==UNKNOWN);
        check(probe.sample(0,true,false,true,0)==PERIPHERAL);
        check(probe.sample(1000,true,false,false,0)==IDLE);
        check(probe.sample(2000,true,true,false,0)==HOST_WAITING);
        check(probe.sample(6999,true,true,false,0)==HOST_WAITING);
        check(probe.sample(7000,true,true,false,0)==HOST_EMPTY);
        check(probe.sample(8000,true,true,false,1)==DETECTED);
        // Detach and reconnect must restart the grace period even with no role change.
        check(probe.sample(9000,true,true,false,0)==HOST_WAITING);
        check(probe.sample(10000,true,false,false,0)==IDLE);
        check(probe.sample(20000,true,true,false,0)==HOST_WAITING);
        // OEMs may omit the feature or broadcast, or leave a stale peripheral flag.
        check(probe.sample(21000,true,false,true,1)==DETECTED);
        check(probe.sample(22000,false,null,null,2)==DETECTED);
        check(!probe.matches(23000,true,0x054c,false,true));
        probe.arm(23000,VIDEO);
        check(!probe.matches(24000,true,0x054c,false,false));
        check(!probe.matches(25000,true,0x1234,false,true));
        check(!probe.matches(26000,false,0x054c,false,true));
        check(!probe.matches(26500,true,0x054c,true,false));
        check(probe.matches(27000,true,0x054c,false,true));
        probe.cancel();
        check(!probe.matches(27001,true,0x054c,false,true));
        probe.arm(28000,VIDEO);
        probe.arm(29000,REMOTE);
        check(probe.target()==REMOTE);
        check(!probe.matches(30000,true,0x054c,false,false)); // HID / MTP
        check(!probe.matches(31000,true,0x054c,false,true));  // UVC
        check(!probe.matches(31500,true,0x054c,true,true));
        check(!probe.matches(32000,true,0x1234,true,false));
        check(!probe.matches(33000,false,0x054c,true,false));
        check(probe.matches(34000,true,0x054c,true,false));
        check(!probe.matches(149000,true,0x054c,true,false));
        probe.cancel();
        check(probe.target()==NONE&&!probe.matches(35000,true,0x054c,true,false));
        System.out.println("PASS: USB role hints, remote/video selection, delayed discovery, timeout and cancellation");
    }
}
