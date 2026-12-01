package erlyberly;

import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangList;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangObject;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TraceLogTest {

    @Test
    public void modFuncHandlesPrintableStringArguments() {
        Map<Object, Object> call = new HashMap<>();
        call.put(TraceLog.ATOM_PID, new OtpErlangString("<0.1.0>"));
        call.put(TraceLog.ATOM_REG_NAME, new OtpErlangAtom("undefined"));
        call.put(new OtpErlangAtom("fn"), new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("lists"),
                new OtpErlangAtom("seq"),
                new OtpErlangString("\u0001\u0003")
        }));

        ModFunc modFunc = new TraceLog(call).getModFunc();

        assertEquals("lists", modFunc.getModuleName());
        assertEquals("seq", modFunc.getFuncName());
        assertEquals(2, modFunc.getArity());
    }

    @Test
    public void completeUpdatesStateSynchronously() {
        Map<Object, Object> call = new HashMap<>();
        call.put(TraceLog.ATOM_PID, new OtpErlangString("<0.1.0>"));
        call.put(TraceLog.ATOM_REG_NAME, new OtpErlangAtom("undefined"));
        call.put(new OtpErlangAtom("timetamp_call_us"), new OtpErlangLong(100));

        OtpErlangTuple fn = new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom("sample"),
                new OtpErlangAtom("run"),
                new OtpErlangList(new OtpErlangObject[]{new OtpErlangLong(1)})
        });
        call.put(new OtpErlangAtom("fn"), fn);

        TraceLog log = new TraceLog(call);
        Map<Object, Object> result = new HashMap<>();
        result.put(new OtpErlangAtom("timetamp_return_us"), new OtpErlangLong(250));
        result.put(TraceLog.RESULT_ATOM, new OtpErlangAtom("ok"));

        log.complete(result);

        assertTrue(log.isComplete());
        assertEquals(150L, log.getDuration());
        assertEquals("ok", log.getResult());
        assertTrue(log.getSummary().contains("=> ok"));
    }
}
