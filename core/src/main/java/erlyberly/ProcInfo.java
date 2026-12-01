/**
 * erlyberly, erlang trace debugger
 * Copyright (C) 2016 Andy Till
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package erlyberly;

import java.util.Map;
import java.util.Objects;

import com.ericsson.otp.erlang.OtpErlangAtom;
import com.ericsson.otp.erlang.OtpErlangLong;
import com.ericsson.otp.erlang.OtpErlangString;
import com.ericsson.otp.erlang.OtpErlangTuple;

/**
 * Domain object for an erlang process.
 */
public class ProcInfo implements Comparable<ProcInfo> {

    private static final OtpErlangAtom TOTAL_HEAP_SIZE_ATOM = new OtpErlangAtom("total_heap_size");

    private static final OtpErlangAtom STACK_SIZE_ATOM = new OtpErlangAtom("stack_size");

    private static final OtpErlangAtom HEAP_SIZE_ATOM = new OtpErlangAtom("heap_size");

    private static final OtpErlangAtom MSG_QUEUE_LEN_ATOM = new OtpErlangAtom("message_queue_len");

    private static final OtpErlangAtom FALSE_ATOM = new OtpErlangAtom("false");

    private static final OtpErlangAtom NAME_ATOM = new OtpErlangAtom("name");

    private static final OtpErlangAtom PID_ATOM = new OtpErlangAtom("pid");

    private static final OtpErlangAtom REDUCTIONS_ATOM = new OtpErlangAtom("reductions");

    private String pid = "";

    private String processName = "";

    private long reductions;

    private long msgQueueLen;

    private long heapSize;

    private long stackSize;

    private long totalHeapSize;

    public void setTotalHeapSize(long value) {
        totalHeapSize = value;
    }

    public long getTotalHeapSize() {
        return totalHeapSize;
    }

    public void setStackSize(long value) {
        stackSize = value;
    }

    public long getStackSize() {
        return stackSize;
    }

    public void setHeapSize(long value) {
        heapSize = value;
    }

    public long getHeapSize() {
        return heapSize;
    }

    public void setMsgQueueLen(long value) {
        msgQueueLen = value;
    }

    public long getMsgQueueLen() {
        return msgQueueLen;
    }

    public void setPid(String value) {
        pid = value;
    }

    public String getPid() {
        return pid;
    }

    public void setProcessName(String value) {
        processName = value;
    }

    public String getProcessName() {
        return processName;
    }

    public void setReductions(long value) {
        reductions = value;
    }

    public long getReductions() {
        return reductions;
    }

    public static ProcInfo toProcessInfo(Map<Object, Object> propList) {
        Object pid = ((OtpErlangString) propList.get(PID_ATOM)).stringValue();

        // 解析进程名（Erlang 端已合并为 name 键，可能是注册名或 initial_call）
        String displayName = "";
        Object nameObj = propList.get(NAME_ATOM);
        if (nameObj instanceof OtpErlangAtom) {
            OtpErlangAtom nameAtom = (OtpErlangAtom) nameObj;
            // 忽略 false（proc_lib:translate_initial_call 无法翻译时返回）和 undefined
            if (!FALSE_ATOM.equals(nameAtom)) {
                displayName = nameAtom.atomValue();
            }
        } else if (nameObj instanceof OtpErlangTuple) {
            OtpErlangTuple mfaTuple = (OtpErlangTuple) nameObj;
            if (mfaTuple.arity() == 3) {
                displayName = mfaToString(mfaTuple);
            }
        } else if (nameObj != null) {
            displayName = Objects.toString(nameObj, "");
        }

        ProcInfo processInfo;

        processInfo = new ProcInfo();
        processInfo.setProcessName(displayName);
        processInfo.setPid(Objects.toString(pid, ""));
        processInfo.setReductions(toLong(propList.get(REDUCTIONS_ATOM)));
        processInfo.setMsgQueueLen(toLong(propList.get(MSG_QUEUE_LEN_ATOM)));
        processInfo.setHeapSize(toLong(propList.get(HEAP_SIZE_ATOM)));
        processInfo.setStackSize(toLong(propList.get(STACK_SIZE_ATOM)));
        processInfo.setTotalHeapSize(toLong(propList.get(TOTAL_HEAP_SIZE_ATOM)));

        return processInfo;
    }

    private static String mfaToString(OtpErlangTuple mfaTuple) {
        String mod;
        String func;
        String arity;

        Object modObj = mfaTuple.elementAt(0);
        Object funcObj = mfaTuple.elementAt(1);
        Object arityObj = mfaTuple.elementAt(2);

        if (modObj instanceof OtpErlangAtom) {
            mod = ((OtpErlangAtom) modObj).atomValue();
        } else {
            mod = modObj.toString();
        }

        if (funcObj instanceof OtpErlangAtom) {
            func = ((OtpErlangAtom) funcObj).atomValue();
        } else {
            func = funcObj.toString();
        }

        if (arityObj instanceof OtpErlangLong) {
            arity = String.valueOf(((OtpErlangLong) arityObj).longValue());
        } else {
            arity = arityObj.toString();
        }

        return mod + ":" + func + "/" + arity;
    }

    private static long toLong(Object object) {
        if (object instanceof OtpErlangLong) {
            return ((OtpErlangLong) object).longValue();
        }
        return 0;
    }

    /**
     * Compares process info objects by process name.
     */
    @Override
    public int compareTo(ProcInfo o) {
        return getProcessName().compareTo(o.getProcessName());
    }

    public String getShortName() {
        String processName2 = getProcessName();
        if(processName2 != null && !"".equals(getProcessName()))
            return getProcessName();
        return getPid();
    }
}
