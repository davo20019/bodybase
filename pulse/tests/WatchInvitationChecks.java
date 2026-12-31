package dev.loor.brand;

public final class WatchInvitationChecks {
    public static void main(String[] args)throws Exception{
        String qr=WatchInvitation.create();
        assert WatchInvitation.accepts(qr);
        String packet=WatchInvitation.seal(qr,"synthetic");
        assert WatchInvitation.open(qr,packet).equals("synthetic");
        assert !packet.contains("synthetic");
        try{WatchInvitation.open(WatchInvitation.create(),packet);throw new AssertionError();}
        catch(java.security.GeneralSecurityException expected){}
    }
}
