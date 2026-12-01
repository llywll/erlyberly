package erlyberly.node;

import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangList;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangObject;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;
import erlyberly.TraceLog;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TraceManagerTest {

    @Test
    public void collateTracesReturnsCallsAndPublishesOnlyMatchingCompletions() {
        TraceManager manager = new TraceManager();
        List<TraceLog> logs = manager.collateTraces(new OtpErlangList(new OtpErlangObject[]{
                trace("call", "unused", 100), trace("return_from", "ok", 250)
        }));

        assertEquals(1, logs.size());
        assertTrue(logs.get(0).isComplete());
        assertEquals("ok", logs.get(0).getResult());
    }

    private static OtpErlangTuple trace(String type, String result, long timestamp) {
        Map<Object, Object> props = new HashMap<>();
        props.put(TraceLog.ATOM_PID, new OtpErlangString("<0.1.0>"));
        props.put(TraceLog.ATOM_REG_NAME, new OtpErlangAtom("undefined"));
        props.put(new OtpErlangAtom(type.equals("call") ? "timetamp_call_us" : "timetamp_return_us"),
                new OtpErlangLong(timestamp));
        if (type.equals("call")) {
            props.put(new OtpErlangAtom("fn"), new OtpErlangTuple(new OtpErlangObject[]{
                    new OtpErlangAtom("sample"), new OtpErlangAtom("run"), new OtpErlangList()
            }));
        } else {
            props.put(TraceLog.RESULT_ATOM, new OtpErlangAtom(result));
        }
        return new OtpErlangTuple(new OtpErlangObject[]{
                new OtpErlangAtom(type), propsToList(props)
        });
    }

    private static OtpErlangList propsToList(Map<Object, Object> props) {
        java.util.ArrayList<OtpErlangObject> entries = new java.util.ArrayList<>();
        props.forEach((key, value) -> entries.add(new OtpErlangTuple(new OtpErlangObject[]{
                (OtpErlangObject) key, (OtpErlangObject) value
        })));
        return new OtpErlangList(entries.toArray(new OtpErlangObject[0]));
    }
}
