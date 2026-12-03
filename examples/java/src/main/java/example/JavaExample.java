package example;

import com.elonzh.dshjk.client.DeepSeekHarness;
import com.elonzh.dshjk.error.TransportClosedException;
import com.elonzh.dshjk.protocol.AssistantStreamFrame;
import com.elonzh.dshjk.protocol.AssistantStreamOutcome;
import com.elonzh.dshjk.protocol.AssistantStreamUpdate;
import com.elonzh.dshjk.protocol.ContentBlock;
import com.elonzh.dshjk.protocol.HarnessNotification;
import com.elonzh.dshjk.protocol.SessionEventData;
import com.elonzh.dshjk.protocol.StreamChunk;
import com.elonzh.dshjk.protocol.TurnEndReason;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;

/** Streams live assistant thinking/reply deltas alongside native SDK lifecycle events. */
public final class JavaExample {
    public static void main(String[] args) {
        try (var harness = new DeepSeekHarness()) {
            System.err.println("[runtime] " + harness.start().getServerInfo());
            var session = harness.session();
            System.err.println("[session] " + session.getId());
            System.err.println("[cwd] " + session.getWorkingDirectory());
            if (args.length == 0) return;

            // Register before run(), so fast notifications are buffered until the subscriber requests them.
            try (var notifications = harness.getClient().subscribe(session.getId());
                 var console = new ConsoleSubscriber(session.getId())) {
                notifications.events().subscribe(console);
                var result = session.runStreaming(args[0]);

                // Closing the owner ends the stream after its buffered events have drained.
                console.expectRuntimeClose();
                harness.close();
                console.awaitCompletion();
                var finish = result.getFinishReason();
                System.err.println("[run complete] " + (finish == null ? "no terminal event" : finish.getWireName()));
                // Text was already printed by onNext(); do not print finalResponse again.
            }
        }
    }

    private static final class ConsoleSubscriber implements Flow.Subscriber<HarnessNotification>, AutoCloseable {
        private final ConsoleDisplay display;
        private final CompletableFuture<Void> completed = new CompletableFuture<>();
        private final AtomicBoolean closing = new AtomicBoolean();
        private volatile Flow.Subscription upstream;

        ConsoleSubscriber(String rootSessionId) { this.display = new ConsoleDisplay(rootSessionId); }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            upstream = subscription;
            subscription.request(1);
        }

        @Override public void onNext(HarnessNotification notification) {
            display.render(notification);
            upstream.request(1); // Ask for the next event only after handling this one.
        }

        @Override public void onError(Throwable error) {
            display.finishOpenLines();
            if (closing.get() && error instanceof TransportClosedException) completed.complete(null);
            else completed.completeExceptionally(error);
        }

        @Override public void onComplete() {
            display.finishOpenLines();
            completed.complete(null);
        }

        void expectRuntimeClose() { closing.set(true); }
        void awaitCompletion() { completed.join(); }
        @Override public void close() { if (upstream != null) upstream.cancel(); }
    }

    private static final class ConsoleDisplay {
        private final String rootSessionId;
        private boolean inReasoning;
        private boolean streamedText;
        private boolean textEndedWithNewline = true;

        ConsoleDisplay(String rootSessionId) { this.rootSessionId = rootSessionId; }

        void render(HarnessNotification notification) {
            var stream = AssistantStreamUpdate.from(notification);
            if (stream != null) {
                if (stream.getSessionId().equals(rootSessionId)) renderStream(stream);
                return;
            }
            if (notification instanceof HarnessNotification.Event event) {
                var data = event.getEvent().getData();
                var prefix = "[" + event.getSessionId() + "] ";
                if (data instanceof SessionEventData.AssistantMessage message) {
                    var text = new StringBuilder();
                    for (var block : message.getMessage().getContent()) {
                        if (block instanceof ContentBlock.Text part) text.append(part.getText());
                    }
                    if (event.getSessionId().equals(rootSessionId)) {
                        finishReasoning();
                        if (streamedText) finishText();
                        else printText(text.toString());
                        streamedText = false;
                    } else {
                        log(prefix + "assistant: " + text);
                    }
                } else if (data instanceof SessionEventData.TurnStarted turn) {
                    log(prefix + "turn " + turn.getTurn() + " started");
                } else if (data instanceof SessionEventData.ToolCalled call) {
                    log(prefix + "tool " + call.getName() + " started: " + call.getCallId());
                } else if (data instanceof SessionEventData.ToolResult result) {
                    var status = Boolean.TRUE.equals(result.getMessage().isError()) ? "error" : "ok";
                    log(prefix + "tool result " + result.getMessage().getToolCallId() + ": " + status);
                } else if (data instanceof SessionEventData.CommandRun command) {
                    log(prefix + "command /" + command.getName() + " started");
                } else if (data instanceof SessionEventData.CommandDone command) {
                    log(prefix + "command " + command.getCommandId() + ": " + command.getKind().getWireName());
                    if (event.getSessionId().equals(rootSessionId) && command.getText() != null) printText(command.getText());
                } else if (data instanceof SessionEventData.TurnEnded turn) {
                    log(prefix + "turn " + turn.getTurn() + ": " + turn.getReason().getKind().getWireName());
                    if (turn.getReason() instanceof TurnEndReason.Error failed) {
                        log(prefix + failed.getError().getCode() + ": " + failed.getError().getMessage());
                    }
                }
            } else if (notification instanceof HarnessNotification.Status status) {
                log("[" + status.getSessionId() + "] status: " + status.getStatus().getWireName());
            } else if (notification instanceof HarnessNotification.SubagentStarted child) {
                log("[subagent started] " + child.getChildSessionId());
            } else if (notification instanceof HarnessNotification.SubagentFinished child) {
                log("[subagent finished] " + child.getChildSessionId() + ": " + child.getStopReason().getWireName());
            }
        }

        private void renderStream(AssistantStreamUpdate update) {
            var frame = update.getFrame();
            if (frame instanceof AssistantStreamFrame.Start) {
                finishOpenLines();
                streamedText = false;
            } else if (frame instanceof AssistantStreamFrame.Chunk chunkFrame) {
                var chunk = chunkFrame.getChunk();
                if (chunk instanceof StreamChunk.ReasoningDelta delta) {
                    if (!inReasoning) {
                        System.err.print("[thinking] ");
                        inReasoning = true;
                    }
                    System.err.print(delta.getText());
                    System.err.flush();
                } else if (chunk instanceof StreamChunk.TextDelta delta) {
                    finishReasoning();
                    var text = delta.getText();
                    if (!text.isEmpty()) {
                        System.out.print(text);
                        System.out.flush();
                        streamedText = true;
                        textEndedWithNewline = text.endsWith("\n");
                    }
                }
            } else if (frame instanceof AssistantStreamFrame.End end) {
                finishOpenLines();
                if (end.getOutcome() instanceof AssistantStreamOutcome.Abandoned) {
                    log("[" + update.getSessionId() + "] stream abandoned");
                }
                streamedText = false;
            }
        }

        void finishOpenLines() {
            finishReasoning();
            finishText();
        }

        private void finishReasoning() {
            if (!inReasoning) return;
            System.err.println();
            System.err.flush();
            inReasoning = false;
        }

        private void finishText() {
            if (!streamedText || textEndedWithNewline) return;
            System.out.println();
            System.out.flush();
            textEndedWithNewline = true;
        }

        private void log(String line) {
            finishReasoning();
            System.err.println(line);
        }

        private void printText(String text) {
            if (text.isEmpty()) return;
            System.out.print(text);
            if (!text.endsWith("\n")) System.out.println();
            System.out.flush();
        }
    }
}
