package dev.codespire.worksource;

import java.util.UUID;
import java.util.regex.Pattern;

<<<<<<< HEAD
/** Authenticated comment coordinates and an optional exact command; no tracker prose on the bus. */
public record WorkSourceActivity(String id,String actorId,GateAnswer answer,java.time.Instant occurredAt,boolean retired, Retirement retirement) {
    public enum Retirement { DELETED, TRANSFERRED }

    /** Older deliveries carry only the retirement flag. */
    public WorkSourceActivity(String id,String actorId,GateAnswer answer,java.time.Instant occurredAt,boolean retired) {
        this(id,actorId,answer,occurredAt,retired,null);
=======
/**
 * Authenticated comment coordinates and an optional exact command; no tracker prose on the bus.
 *
 * @param answer the complete command, with every value it binds, or null
 * @param command the command the comment starts with, complete or not; null for prose and from an older gateway
 * @param unrestricted whether everyone who can read the ticket can read this comment. False when its readers are limited or
 *                     not known, an older gateway included: then nothing about the comment may be said on the ticket
 */
public record WorkSourceActivity(String id,String actorId,GateAnswer answer,java.time.Instant occurredAt,boolean retired,Command command,
                                 boolean unrestricted) {
    public WorkSourceActivity(String id,String actorId,GateAnswer answer,java.time.Instant occurredAt,boolean retired) {
        this(id,actorId,answer,occurredAt,retired,null,false);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }
    public WorkSourceActivity(String id,String actorId,GateAnswer answer) {this(id,actorId,answer,null,false);}
<<<<<<< HEAD
    public WorkSourceActivity at(java.time.Instant time) {return new WorkSourceActivity(id,actorId,answer,time,retired,retirement);}
=======
    public WorkSourceActivity at(java.time.Instant time) {return new WorkSourceActivity(id,actorId,answer,time,retired,command,unrestricted);}
    /** Only an adapter that knows who can read the comment may call this. */
    public WorkSourceActivity withoutRestriction() {return new WorkSourceActivity(id,actorId,answer,occurredAt,retired,command,true);}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    private static final Pattern COMMAND=Pattern.compile("^/(approve|reject) ([0-9a-fA-F-]{36}) ([1-9][0-9]*) ([0-9a-f]{40}|[0-9a-f]{64}|-)$");
    public record GateAnswer(UUID gateId,long generation,String artifact,boolean approve) {}
    /** @param bare the whole comment is the lower-case word alone, with nothing after it */
    public record Command(String word,boolean bare) {}
    public static WorkSourceActivity comment(String id,String actor,String text) {
        GateAnswer answer=null;
        var match=COMMAND.matcher(text==null?"":text.strip());
        if(match.matches())try {
            answer=new GateAnswer(UUID.fromString(match.group(2)),Long.parseLong(match.group(3)),
                    "-".equals(match.group(4))?null:match.group(4),"approve".equals(match.group(1)));
        }catch(IllegalArgumentException malformed){ /* Not a workflow command. */ }
        String word=SlashCommand.word(text);
        return new WorkSourceActivity(id,actor,answer,null,false,word==null?null:new Command(word,text.strip().equals("/"+word)),false);
    }
}
