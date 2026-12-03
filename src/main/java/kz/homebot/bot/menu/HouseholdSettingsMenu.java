package kz.homebot.bot.menu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.repository.MemberRepository;
import kz.homebot.service.HouseholdSettingsService;
import kz.homebot.service.HouseholdSettingsService.Preferences;
import kz.homebot.service.HouseholdSettingsService.Switch;
import kz.homebot.service.HouseholdSettingsService.TimeSetting;
import kz.homebot.service.ManagerElectionService;
import kz.homebot.service.ManagerElectionService.Election;
import kz.homebot.service.MessageService;
import kz.homebot.service.PrivateAlertService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Component
public class HouseholdSettingsMenu implements CallbackRouter.Handler, InteractionReplyRouter.Handler, MainMenuHandler.Destination {
    private static final String KIND = "houseSettings";
    private static final int PAGE_SIZE = 8;
    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler main;
    private final HouseholdSettingsService settings;
    private final ManagerElectionService elections;
    private final MemberRepository members;
    private final MessageService messages;
    private final ObjectMapper json;
    private final PrivateAlertService privateAlerts;

    public HouseholdSettingsMenu(SessionStore sessions, MenuViews views, MainMenuHandler main,
                                 HouseholdSettingsService settings, ManagerElectionService elections,
                                 MemberRepository members, MessageService messages, ObjectMapper json,
                                 PrivateAlertService privateAlerts) {
        this.sessions = sessions;
        this.views = views;
        this.main = main;
        this.settings = settings;
        this.elections = elections;
        this.members = members;
        this.messages = messages;
        this.json = json;
        this.privateAlerts = privateAlerts;
    }

    @Override public String kind() { return "g"; }
    @Override public String replyKind() { return KIND; }
    @Override public boolean supports(String action) { return List.of("notifications", "quiet", "night").contains(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        var member = call.member();
        var policy = settings.forHousehold(member.getHousehold().getId());
        var row = sessions.navigate(member, call.message().getChatId(), KIND, "show", write(new Draft(action, policy.version(), 0, null)));
        show(row, member, call.output());
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        String[] data = call.data().split(":", -1);
        if (data.length == 2 && "vote".equals(data[1]) && data[0].matches("[0-9a-f]{32}")) {
            vote(call, data[0]);
            return;
        }
        if (call.data().endsWith(":confirm")) {
            confirm(call);
            return;
        }
        var result = sessions.withButton(call, KIND, (row, action) -> navigate(row, action, call.member()));
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        call.answer().send(null);
        var next = result.get();
        switch (next.state()) {
            case "closed" -> main.submenu(call, "settings", messages.getMessage("v2.empty"));
            case "home" -> views.main(call.member(), next.chatId(), messages.getMessage("menu.title"), call.output());
            default -> show(next, call.member(), call.output());
        }
    }

    private InteractionSession navigate(InteractionSession row, String action, Member member) {
        var draft = read(row);
        if ("cancel".equals(action) || "home".equals(action) || "back".equals(action) && "show".equals(row.state())) {
            return sessions.advance(row, "home".equals(action) ? "home" : "closed", row.payload(), true);
        }
        if ("back".equals(action)) {
            return sessions.advance(row, "review".equals(row.state()) ? "pick" : "show", row.payload(), false);
        }
        var current = settings.forHousehold(row.householdId());
        if ("show".equals(row.state()) && "notifications".equals(draft.area()) && "privateAlerts".equals(action)) {
            return sessions.advance(row, "privateAlerts", row.payload(), false);
        }
        if ("privateAlerts".equals(row.state()) && List.of("privateOn", "privateOff").contains(action)) {
            return privateAlerts.changeEnabled(member, "privateOn".equals(action))
                    ? sessions.advance(row, "privateAlerts", row.payload(), false) : null;
        }
        boolean manager = current.managedBy(member);
        if ("notifications".equals(draft.area()) && "show".equals(row.state()) && "manager".equals(action)
                && (manager || current.managerId() == null)) {
            return move(row, "pick", new Draft(draft.area(), current.version(), 0, null));
        }
        if ("pick".equals(row.state()) && (manager || current.managerId() == null)) {
            var candidates = candidates(member, current.managerId());
            if (action.matches("person:[0-9a-z]{1,13}")) {
                long target = Long.parseLong(action.substring(7), 36);
                if (candidates.stream().anyMatch(person -> person.getId() == target)) {
                    return move(row, "review", new Draft(draft.area(), draft.version(), draft.page(), target));
                }
            }
            if (action.matches("page:[0-9]{1,6}")) {
                int page = Integer.parseInt(action.substring(5));
                if (page * PAGE_SIZE < candidates.size()) {
                    return move(row, "pick", new Draft(draft.area(), draft.version(), page, null));
                }
            }
            return null;
        }
        if (!manager || current.version() != draft.version()) {
            return null;
        }
        if ("retry".equals(action) && row.state().endsWith("Input")) {
            return sessions.advance(row, row.state(), row.payload(), false);
        }
        if (!"show".equals(row.state())) {
            return null;
        }
        if ("edit".equals(action) && !"notifications".equals(draft.area())) {
            return sessions.advance(row, draft.area() + "Input", row.payload(), false);
        }
        if ("dinner".equals(action) && "notifications".equals(draft.area())) {
            return sessions.advance(row, "dinnerInput", row.payload(), false);
        }
        Switch setting = switch (draft.area()) {
            case "night" -> "night".equals(action) ? Switch.NIGHT : null;
            case "notifications" -> switch (action) {
                case "morning" -> Switch.MORNING;
                case "deadlines" -> Switch.DEADLINES;
                case "urgent" -> Switch.URGENT;
                default -> null;
            };
            default -> null;
        };
        if (setting == null || !settings.changeSwitch(member, draft.version(), setting, !enabled(current, setting))) {
            return null;
        }
        return move(row, "show", new Draft(draft.area(), draft.version() + 1, 0, null));
    }

    private void confirm(CallbackRouter.Call call) {
        var result = sessions.withHouseholdConfirmation(call, KIND, (row, action) -> {
            if ("confirmed".equals(row.state())) {
                return new ManagerAction(null, "settings.managerSaved");
            }
            if (!"review".equals(row.state())) {
                return null;
            }
            var draft = read(row);
            var policy = settings.forHousehold(row.householdId());
            if (policy.version() != draft.version()) {
                return null;
            }
            if (policy.managerId() == null) {
                return elections.propose(call.member(), draft.target()).map(election -> {
                    sessions.finish(row, Long.toString(election.id()));
                    return new ManagerAction(election, "settings.electionStarted");
                }).orElse(null);
            }
            if (!elections.transfer(call.member(), draft.target(), draft.version())) {
                return null;
            }
            sessions.finish(row, "transfer");
            return new ManagerAction(null, "settings.managerSaved");
        });
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        var completed = result.get();
        call.answer().send(messages.getMessage(completed.message()));
        var election = completed.election();
        if (election == null) {
            main.submenu(call, "settings", messages.getMessage("settings.managerSaved"));
        } else if (election.messageId() == null && elections.claim(election.id())) {
            var sent = call.output().send(election.chat(), ballot(election), MenuViews.keyboard(List.of(
                    MenuViews.row(messages.getMessage("settings.vote"), "v2:g:" + election.token() + ":vote"))));
            if (sent != null && sent.getMessageId() != null) {
                elections.announced(election.id(), sent.getMessageId());
            }
        }
    }

    private void vote(CallbackRouter.Call call, String token) {
        int message = call.message().getMessageId();
        var result = elections.vote(call.member(), call.message().getChatId(), token, message);
        if (result.isEmpty() || !result.get().passed() && !result.get().expiresAt().isAfter(Instant.now())) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        var election = result.get();
        call.answer().send(messages.getMessage(election.passed() ? "settings.managerSaved" : "call.voted"));
        var buttons = election.passed() ? List.<org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow>of()
                : List.of(MenuViews.row(messages.getMessage("settings.vote"), "v2:g:" + election.token() + ":vote"));
        call.output().edit(election.chat(), message, ballot(election), MenuViews.keyboard(buttons));
    }

    @Override
    public void reply(InteractionSession expected, Member member, Message message, TelegramOutput output) {
        var next = sessions.withReply(expected, row -> {
            var draft = read(row);
            String input = message.getText() == null ? "" : message.getText().strip();
            boolean changed;
            if ("quietInput".equals(row.state())) {
                String[] window = input.split("\\s*[-–]\\s*", -1);
                if (window.length != 2 || parseTime(window[0]) == null || parseTime(window[1]) == null) {
                    return row;
                }
                changed = settings.changeQuietHours(member, draft.version(), parseTime(window[0]), parseTime(window[1]));
            } else if ("nightInput".equals(row.state()) || "dinnerInput".equals(row.state())) {
                var time = parseTime(input);
                if (time == null) {
                    return row;
                }
                changed = settings.changeTime(member, draft.version(),
                        "nightInput".equals(row.state()) ? TimeSetting.NIGHT : TimeSetting.DINNER, time);
            } else {
                return null;
            }
            return changed ? move(row, "show", new Draft(draft.area(), draft.version() + 1, 0, null)) : null;
        });
        if (next.isEmpty()) {
            output.send(expected.chatId(), messages.getMessage("v2.stale"), null);
        } else if (expected.version() == next.get().version()) {
            output.send(expected.chatId(), messages.getMessage("settings.prompt." + expected.state()), null);
        } else {
            show(next.get(), member, output);
        }
    }

    private void show(InteractionSession row, Member member, TelegramOutput output) {
        var draft = read(row);
        var policy = settings.forHousehold(row.householdId());
        var options = new ArrayList<MenuViews.Button>();
        var names = candidates(member, null);
        String manager = names.stream().filter(person -> person.getId().equals(policy.managerId()))
                .map(Member::getDisplayName).findFirst().orElseGet(() -> messages.getMessage("settings.noManager"));
        String text = messages.getMessage("settings.manager", manager);
        if ("privateAlerts".equals(row.state())) {
            if (privateAlerts.started(member)) {
                boolean enabled = privateAlerts.enabled(member);
                text = messages.getMessage("settings.privateAlertsSummary", status(enabled));
                options.add(new MenuViews.Button(enabled ? "settings.turnOff" : "settings.turnOn",
                        enabled ? "privateOff" : "privateOn"));
            } else {
                text = messages.getMessage("settings.privateAlertsStart");
            }
        } else if ("pick".equals(row.state())) {
            var candidates = candidates(member, policy.managerId());
            text += "\n" + messages.getMessage("settings.pickManager");
            int end = Math.min(candidates.size(), (draft.page() + 1) * PAGE_SIZE);
            for (int i = draft.page() * PAGE_SIZE; i < end; i++) {
                Member person = candidates.get(i);
                options.add(new MenuViews.Button("menu.value", "person:" + Long.toString(person.getId(), 36), person.getDisplayName()));
            }
            if (draft.page() > 0) {
                options.add(new MenuViews.Button("catalog.previous", "page:" + (draft.page() - 1)));
            }
            if (end < candidates.size()) {
                options.add(new MenuViews.Button("catalog.next", "page:" + (draft.page() + 1)));
            }
        } else if ("review".equals(row.state())) {
            String candidate = names.stream().filter(person -> person.getId().equals(draft.target()))
                    .map(Member::getDisplayName).findFirst().orElse(null);
            if (candidate != null) {
                text += "\n" + messages.getMessage(policy.managerId() == null ? "settings.electPreview" : "settings.transferPreview", candidate);
                options.add(new MenuViews.Button("menu.confirm", "confirm"));
            }
        } else if (row.state().endsWith("Input")) {
            options.add(new MenuViews.Button("v2.retry", "retry"));
        } else {
            boolean canEdit = policy.managedBy(member);
            switch (draft.area()) {
                case "notifications" -> {
                    for (String key : List.of("morning", "deadlines", "urgent")) {
                        boolean active = enabled(policy, Switch.valueOf(key.toUpperCase(java.util.Locale.ROOT)));
                        String label = messages.getMessage("settings." + key, status(active));
                        text += "\n" + label;
                        if (canEdit) {
                            options.add(new MenuViews.Button("menu.value", key, label));
                        }
                    }
                    text += "\n" + messages.getMessage("settings.dinnerTime", policy.dinnerTime());
                    if (canEdit) {
                        options.add(new MenuViews.Button("settings.dinnerEdit", "dinner"));
                    }
                    if (canEdit || policy.managerId() == null) {
                        options.add(new MenuViews.Button(canEdit ? "settings.transfer" : "settings.elect", "manager"));
                    }
                    options.add(new MenuViews.Button("settings.privateAlerts", "privateAlerts"));
                }
                case "quiet" -> {
                    text += "\n" + messages.getMessage("settings.quietSummary", policy.quietFrom(), policy.quietTo());
                    if (canEdit) {
                        options.add(new MenuViews.Button("settings.editTime", "edit"));
                    }
                }
                case "night" -> {
                    text += "\n" + messages.getMessage("settings.nightSummary", status(policy.nightEnabled()), policy.nightTime());
                    if (canEdit) {
                        options.add(new MenuViews.Button(policy.nightEnabled() ? "settings.turnOff" : "settings.turnOn", "night"));
                        options.add(new MenuViews.Button("settings.editTime", "edit"));
                    }
                }
                default -> throw new IllegalStateException("Unexpected settings area");
            }
        }
        options.add(new MenuViews.Button("menu.back", "back"));
        options.add(new MenuViews.Button("menu.cancel", "cancel"));
        options.add(new MenuViews.Button("menu.home", "home"));
        views.send(row, kind(), text, options, output);
        if (row.state().endsWith("Input")) {
            var sent = output.send(row.chatId(), messages.getMessage("settings.prompt." + row.state()),
                    ForceReplyKeyboard.builder().forceReply(true).build());
            if (sent != null && sent.getMessageId() != null) {
                sessions.bindPrompt(row, sent.getMessageId());
            }
        }
    }

    private String ballot(Election election) {
        return election.passed() ? messages.getMessage("settings.manager", election.candidate())
                : messages.getMessage("settings.ballot", election.candidate(), election.votes(), election.needed());
    }

    private List<Member> candidates(Member member, Long exclude) {
        return members.findByHousehold(member.getHousehold()).stream().filter(person -> !person.getId().equals(exclude))
                .sorted(Comparator.comparing(Member::getId)).toList();
    }

    private String status(boolean active) {
        return messages.getMessage(active ? "settings.on" : "settings.off");
    }

    private boolean enabled(Preferences policy, Switch setting) {
        return switch (setting) {
            case MORNING -> policy.morningEnabled();
            case DEADLINES -> policy.deadlineEnabled();
            case NIGHT -> policy.nightEnabled();
            case URGENT -> policy.urgentQuietOverride();
        };
    }

    private static LocalTime parseTime(String text) {
        return text.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]") ? LocalTime.parse(text) : null;
    }

    private InteractionSession move(InteractionSession row, String step, Draft draft) {
        return sessions.advance(row, step, write(draft), false);
    }

    private Draft read(InteractionSession row) {
        try {
            return json.readValue(row.payload(), Draft.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid settings draft", failure);
        }
    }

    private String write(Draft draft) {
        try {
            return json.writeValueAsString(draft);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not save settings draft", failure);
        }
    }

    private record Draft(String area, int version, int page, Long target) {}
    private record ManagerAction(Election election, String message) {}
}
