package com.enterprise.ai.runtime.execution.kernel;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** One request per VM. The worker class path contains only this entry point, the JS kernel and Rhino. */
public final class PluginWorkerMain {
    static final int MAX_RESPONSE = 128 * 1024;

    private PluginWorkerMain() {}

    public static void main(String[] args) throws IOException {
        var input = new DataInputStream(System.in);
        var output = new DataOutputStream(System.out);
        output.writeLong(ProcessHandle.current().pid());
        String code = input.readUTF();
        String inputs = input.readUTF();
        long timeout = input.readLong();
        try {
            String envelope = RuntimeCodeSandbox.runEnvelope(code, inputs, timeout);
            if (envelope.length() > 32768) {
                output.writeUTF("RUNTIME_GRAPH_CODE_OUTPUT_TOO_LARGE");
            } else {
                byte[] bytes = envelope.getBytes(StandardCharsets.UTF_8);
                output.writeUTF("OK");
                output.writeInt(bytes.length);
                output.write(bytes);
            }
        } catch (RuntimeCodeSandbox.CodeFailure failure) {
            // Never pass exception details containing user code, input strings, or host paths.
            output.writeUTF(failure.code());
        }
        output.flush();
    }
}
