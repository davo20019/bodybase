package dev.loor.night;

public class WatchWifiChecks {
    public static void main(String[] args){
        var home=new WatchWifi(1,"10.0.0.2","10.0.0.1","fe80::1","fe80::2");
        // A cellular detour and a complete Wi-Fi rejoin both recover.
        assert !home.accepts(null);
        assert home.accepts(home);
        assert home.accepts(new WatchWifi(2,"10.0.0.2","10.0.0.1","fe80::1","fe80::2"));
        assert !home.accepts(new WatchWifi(1,"10.0.0.3","10.0.0.1","fe80::1","fe80::2"));
        assert !home.accepts(new WatchWifi(2,"10.0.0.2","10.0.0.4","fe80::1","fe80::2"));
        assert !home.accepts(new WatchWifi(2,"10.0.0.2","10.0.0.1","fe80::3","fe80::2"));
        assert !home.accepts(new WatchWifi(2,"10.0.0.2","10.0.0.1","","fe80::2"));
        var local=new WatchWifi(1,"10.0.0.2","10.0.0.1","","fe80::2");
        assert local.accepts(new WatchWifi(2,"10.0.0.2","10.0.0.1","","fe80::2"));
        assert !local.accepts(new WatchWifi(2,"10.0.0.2","10.0.0.1","","fe80::3"));
        var noIdentity=new WatchWifi(1,"10.0.0.2","10.0.0.1","","");
        assert noIdentity.accepts(noIdentity);
        assert !noIdentity.accepts(new WatchWifi(2,"10.0.0.2","10.0.0.1","",""));
    }
}
