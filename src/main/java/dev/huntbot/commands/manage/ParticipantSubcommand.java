package dev.huntbot.commands.manage;

import dev.huntbot.api.util.Configured;
import dev.huntbot.commands.Subcommand;
import dev.huntbot.util.logging.ExceptionHandler;
import dev.huntbot.util.logging.Log;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

public class ParticipantSubcommand extends Subcommand implements Configured {
    public ParticipantSubcommand(SlashCommandInteractionEvent event) {
        super(event);
    }

    @Override
    public void execute() {
        this.event.deferReply(true).queue(null, e -> ExceptionHandler.deferHandle(this.interaction, this, e));

        String roleId = Objects.requireNonNull(this.event.getOption("role")).getAsRole().getId();
        String channelId = Objects.requireNonNull(this.event.getOption("channel")).getAsChannel().getId();
        long endTimestamp = Objects.requireNonNull(this.event.getOption("timestamp")).getAsLong();

        Guild guild = Objects.requireNonNull(this.event.getGuild());
        TextChannel channel = guild.getTextChannelById(channelId);
        Role role = guild.getRoleById(roleId);

        boolean isRoleInvalid = role == null
            || (role.getPermissionsRaw() & ~guild.getPublicRole().getPermissionsRaw()) != 0
            || guild.getChannels().stream().anyMatch(c ->
                c.getPermissionContainer().getPermissionOverride(role) != null);

        if (channel == null) {
            this.event.getInteraction().getHook().editOriginal("Invalid channel!").queue(null,
                e -> ExceptionHandler.replyHandle(this.event, ParticipantSubcommand.class, e)
            );
            return;
        }

        if (isRoleInvalid) {
            this.event.getInteraction().getHook().editOriginal("Invalid role!").queue(null,
                e -> ExceptionHandler.replyHandle(this.event, ParticipantSubcommand.class, e)
            );
            return;
        }

        this.event.getInteraction().getHook().editOriginal(STRS.getParticipantStarted().formatted(roleId)).queue(null,
            e -> ExceptionHandler.replyHandle(this.event, ParticipantSubcommand.class, e)
        );

        giveParticipantRole(channel, guild, role, endTimestamp);
    }

    private void giveParticipantRole(TextChannel channel, Guild guild, Role role, long endTimestamp) {
        Set<String> userIds = new HashSet<>();
        List<CompletableFuture<Void>> tasks = new ArrayList<>();
        AtomicInteger messageCount = new AtomicInteger();

        channel.getIterableHistory()
            .cache(false)
            .forEachAsync((message) -> {
                int count = messageCount.incrementAndGet();
                if (count % 1000 == 0) {
                    Log.info(ParticipantSubcommand.class,
                        "Processed %,d messages for role %s".formatted(count, role.getName()));
                }

                String userId = message.getAuthor().getId();

                if (message.getTimeCreated().toEpochSecond() > endTimestamp
                    || message.getAuthor().isBot()
                    || !userIds.add(userId)) {
                    return true;
                }

                CompletableFuture<Void> task = new CompletableFuture<>();
                tasks.add(task);

                guild.retrieveMember(message.getAuthor()).queue(
                    member -> {
                        if (member.getRoles().contains(role)) {
                            task.complete(null);
                            return;
                        }

                        guild.addRoleToMember(member, role).queue(
                            v -> {
                                Log.info(ParticipantSubcommand.class,
                                    "Added role %s to user %s".formatted(role.getName(), userId));
                                task.complete(null);
                            },
                            e -> {
                                Log.error(ParticipantSubcommand.class,
                                    "Failed to add role %s to user %s".formatted(role.getName(), userId), e);
                                task.complete(null);
                            }
                        );
                    },
                    e -> {
                        if (!e.getMessage().contains("Unknown Member") && !e.getMessage().contains("Unknown User")) {
                            Log.error(ParticipantSubcommand.class, "Failed to find guild emember %s.", e);
                        }
                        task.complete(null);
                    }
                );

                return true;
            })
            .thenCompose(v -> CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)))
            .thenRun(() -> Log.info(ParticipantSubcommand.class,
                "Finished processing all users for role %s".formatted(role.getName()), true))
            .exceptionally(e -> {
                ExceptionHandler.replyHandle(this.event, ParticipantSubcommand.class, e);
                return null;
            });
    }
}
