package dev.loor.night;

/** Network scope of one user-started receiver. The watch dials this exact IPv4 address. */
record WatchWifi(long handle, String address, String gateway, String router6, String local6) {
    boolean accepts(WatchWifi candidate){
        if(candidate==null || !address.equals(candidate.address))return false;
        // Switching the default to cellular and back can leave the original Wi-Fi intact.
        if(handle==candidate.handle)return true;
        // A full rejoin gets a new Android network handle. A private IPv4 subnet alone
        // is common across unrelated networks. Compare the original link as well.
        if(gateway.isEmpty() || !gateway.equals(candidate.gateway))return false;
        if(!router6.isEmpty())return router6.equals(candidate.router6);
        return !local6.isEmpty() && local6.equals(candidate.local6);
    }
}
