package dev.loor.pulse;

import static dev.loor.pulse.PhoneHandoff.*;

public final class PhoneHandoffChecks {
    public static void main(String[] args){
        assert choose(true,false,false,false)==MOVE_SAVED;
        assert choose(true,false,false,true)==CONNECT;
        assert choose(true,true,false,false)==WAIT;
        assert choose(true,true,true,false)==CONNECT;
        assert choose(false,false,false,false)==WAIT;
        assert choose(false,false,false,true)==CONNECT;
    }
}
