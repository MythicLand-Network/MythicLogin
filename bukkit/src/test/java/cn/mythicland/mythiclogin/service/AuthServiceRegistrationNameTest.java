package cn.mythicland.mythiclogin.service;

import cn.mythicland.framework.moderation.NameModeration;
import cn.mythicland.framework.moderation.NameModeration.Verdict;
import cn.mythicland.mythiclogin.common.premium.PremiumSettings;
import cn.mythicland.mythiclogin.config.key.MessageKey;
import cn.mythicland.mythiclogin.config.model.PluginSettings;
import cn.mythicland.mythiclogin.config.model.RestrictionSettings;
import cn.mythicland.mythiclogin.domain.account.Account;
import cn.mythicland.mythiclogin.domain.account.AccountRepository;
import cn.mythicland.mythiclogin.domain.session.SessionSettings;
import cn.mythicland.mythiclogin.manager.ConfigManager;
import cn.mythicland.mythiclogin.manager.DataManager;
import cn.mythicland.mythiclogin.model.AuthState;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuthServiceRegistrationNameTest {
    private static final String PASSWORD = "test-password";

    private final JavaPlugin plugin = mock(JavaPlugin.class);
    private final MessageService messages = new MessageService();
    private final PasswordService passwords = new PasswordService();
    private final DataManager dataManager = mock(DataManager.class);
    private final AuthSessionManager sessions = new AuthSessionManager();
    private final ConfigManager configManager = mock(ConfigManager.class);
    private final PluginSettings settings = mock(PluginSettings.class);
    private final AuthService authService = new AuthService(
            this.plugin,
            null,
            this.configManager,
            this.dataManager,
            this.messages,
            this.passwords,
            mock(DisplayService.class),
            this.sessions,
            mock(RestrictionService.class),
            null,
            mock(PremiumBridge.class)
    );

    @BeforeEach
    void configureAuthentication() {
        RestrictionSettings restrictions = mock(RestrictionSettings.class);
        when(restrictions.getMinPasswordLength()).thenReturn(4);
        when(restrictions.getMaxPasswordLength()).thenReturn(26);
        when(this.settings.restrictions()).thenReturn(restrictions);
        when(this.settings.session()).thenReturn(new SessionSettings(true, 5));
        when(this.configManager.getSettings()).thenReturn(this.settings);
        when(this.configManager.nameModeration()).thenReturn(NameModeration.DISABLED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Alice_中文1", "測試", "𠮷〇", "0123456789"})
    void allowedNameReachesAccountCreation(String name) {
        when(this.settings.allowChineseRegistration()).thenReturn(true);
        AccountRepository repository = mock(AccountRepository.class);
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();

        assertEquals(this.messages.get(MessageKey.AUTH_ALREADY_REGISTERED), this.register(name));
        verify(repository).create(any());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"Player.", "Player-Name", " Player", "Player\n", "いいさん", "Ａlice", "玩家１", "名🙂", "、", ""}
    )
    void invalidNameIsRejectedBeforeDatabaseAccess(String name) {
        assertEquals(this.messages.get(MessageKey.AUTH_REGISTER_NAME_INVALID), this.register(name));
        verifyNoInteractions(this.dataManager);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Legacy.", "いい", " 旧用户 ", "旧用户、", " Legacy"})
    void existingAccountCanLogInWithNameDisallowedForNewRegistrations(String name) {
        when(this.settings.allowChineseLogin()).thenReturn(true);
        Player player = this.player(name);
        when(player.isOnline()).thenReturn(true);
        Account account = new Account(
                name.toLowerCase(Locale.ROOT), name, this.passwords.hash(PASSWORD),
                null, 1L, 1L, null, false, false
        );
        this.sessions.setPending(player, AuthState.PENDING_LOGIN, account, 60);
        AccountRepository repository = mock(AccountRepository.class);
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();

        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        doAnswer(invocation -> {
                    invocation.<Runnable>getArgument(1).run();
                    return null;
                }
        ).when(scheduler).runTask(eq(this.plugin), any(Runnable.class));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);

            assertEquals(this.authService.loginSuccessMessage(account),
                    this.authService.login(player, PASSWORD).join()
            );
            assertTrue(this.authService.isAuthenticated(player));
            verify(this.configManager, never()).nameModeration();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Alice_中文1", "測試", "𠮷〇"})
    void chineseRegistrationIsRejectedByDefaultBeforeDatabaseAccess(String name) {
        assertEquals(this.messages.get(MessageKey.AUTH_CHINESE_REGISTRATION_DISABLED), this.register(name));
        verifyNoInteractions(this.dataManager);
    }

    @Test
    void asciiRegistrationRemainsAllowedByDefault() {
        AccountRepository repository = mock(AccountRepository.class);
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();

        this.register("Alice_123");
        verify(repository).create(any());
    }

    @Test
    void chineseLoginIsRejectedByDefaultBeforePasswordVerification() {
        Player player = this.player("旧用户");
        assertEquals(
                this.messages.get(MessageKey.AUTH_CHINESE_LOGIN_DISABLED),
                this.authService.login(player, PASSWORD).join()
        );
        assertFalse(this.authService.isAuthenticated(player));
        verifyNoInteractions(this.dataManager);
    }

    @Test
    void chineseSessionCannotAutoLoginWhenDisabled() {
        Player player = this.player("旧用户");
        when(player.isOnline()).thenReturn(true);
        when(player.getAddress()).thenReturn(new InetSocketAddress("127.0.0.1", 10000));
        Account account = Account.registered("旧用户", "hash", "127.0.0.1", System.currentTimeMillis())
                .withLoginMeta("127.0.0.1", System.currentTimeMillis(), true);
        AccountRepository repository = mock(AccountRepository.class);
        when(repository.findByExactPlayerName("旧用户")).thenReturn(Optional.of(account));
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();
        when(this.settings.premium()).thenReturn(PremiumSettings.disabled());
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        doAnswer(invocation -> {
                    invocation.<Runnable>getArgument(1).run();
                    return null;
                }
        ).when(scheduler).runTask(eq(this.plugin), any(Runnable.class));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            this.authService.handleJoin(player);
            verify(player).kickPlayer(this.messages.get(MessageKey.AUTH_CHINESE_LOGIN_DISABLED));
            assertFalse(this.authService.isAuthenticated(player));
        }
    }

    @Test
    void registrationAwaitsReviewThenDatabaseCreationThenMainThreadAuthentication() {
        var decision = new CompletableFuture<Verdict>();
        NameModeration moderation = mock(NameModeration.class);
        when(moderation.check("Tester")).thenReturn(decision);
        when(this.configManager.nameModeration()).thenReturn(moderation);
        AccountRepository repository = mock(AccountRepository.class);
        when(repository.create(any())).thenReturn(true);
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();
        Player player = this.player("Tester");
        when(player.isOnline()).thenReturn(true);
        this.sessions.setPending(player, AuthState.UNREGISTERED, null, 60);

        var authenticate = new AtomicReference<Runnable>();
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        doAnswer(call -> {
                    authenticate.set(call.getArgument(1));
                    return null;
                }
        ).when(scheduler).runTask(eq(this.plugin), any(Runnable.class));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            var registration = this.authService.register(player, PASSWORD, PASSWORD);
            assertFalse(registration.isDone());
            assertEquals(
                    this.messages.get(MessageKey.AUTH_REGISTER_PENDING),
                    this.authService.register(player, PASSWORD, PASSWORD).join()
            );
            verify(moderation).check("Tester");
            verify(repository, never()).create(any());
            decision.complete(Verdict.ALLOW);
            verify(repository).create(any());
            assertFalse(registration.isDone());
            assertFalse(this.authService.isAuthenticated(player));
            authenticate.get().run();
            assertEquals(this.messages.get(MessageKey.AUTH_REGISTER_SUCCESS), registration.join());
            assertTrue(this.authService.isAuthenticated(player));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Verdict.class, names = {"REJECT", "REVIEW", "UNAVAILABLE"})
    void failedReviewLeavesNoAccountAndAllowsRetry(Verdict verdict) {
        when(this.configManager.nameModeration()).thenReturn(name -> CompletableFuture.completedFuture(verdict));
        AccountRepository repository = mock(AccountRepository.class);
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();
        Player player = this.player("Tester");
        this.sessions.setPending(player, AuthState.UNREGISTERED, null, 60);
        assertEquals("§c你不能使用这个ID, 请更换后重试。", this.authService.register(player, PASSWORD, PASSWORD).join());
        verify(repository, never()).create(any());
        assertFalse(this.authService.isAuthenticated(player));

        when(repository.hasNameExemption("Tester")).thenReturn(true);
        this.authService.register(player, PASSWORD, PASSWORD).join();
        verify(repository).create(any());
    }

    @Test
    void fourthRejectedIdSuspendsFurtherReviewsFromTheSameAddressAcrossSessions() {
        NameModeration moderation = mock(NameModeration.class);
        when(moderation.check(any())).thenReturn(CompletableFuture.completedFuture(Verdict.REJECT));
        when(this.configManager.nameModeration()).thenReturn(moderation);
        AccountRepository repository = mock(AccountRepository.class);
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();
        for (int i = 0; i < 5; i++) {
            Player player = this.player("Name" + i);
            when(player.getAddress()).thenReturn(new InetSocketAddress("127.0.0.1", 10000 + i));
            this.sessions.setPending(player, AuthState.UNREGISTERED, null, 60);
            assertEquals(
                    this.messages.get(MessageKey.AUTH_NAME_REJECTED),
                    this.authService.register(player, PASSWORD, PASSWORD).join()
            );
        }
        verify(moderation, never()).check("Name4");
        verify(repository, never()).create(any());
    }

    @Test
    void oldReviewCannotCreateAnAccountAfterReconnect() {
        var decision = new CompletableFuture<Verdict>();
        when(this.configManager.nameModeration()).thenReturn(name -> decision);
        AccountRepository repository = mock(AccountRepository.class);
        when(this.dataManager.getAccountRepository()).thenReturn(repository);
        this.runDatabaseTasksInline();
        Player player = this.player("Tester");
        this.sessions.setPending(player, AuthState.UNREGISTERED, null, 60);
        var registration = this.authService.register(player, PASSWORD, PASSWORD);
        this.sessions.prepareJoin(player);
        decision.complete(Verdict.ALLOW);
        assertEquals(this.messages.get(MessageKey.AUTH_REGISTER_FAILED), registration.join());
        verify(repository, never()).create(any());
    }

    private String register(String name) {
        Player player = this.player(name);
        this.sessions.setPending(player, AuthState.UNREGISTERED, null, 60);
        return this.authService.register(player, PASSWORD, PASSWORD).join();
    }

    private Player player(String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        return player;
    }

    private void runDatabaseTasksInline() {
        ExecutorService executor = mock(ExecutorService.class);
        doAnswer(invocation -> {
                    invocation.<Runnable>getArgument(0).run();
                    return null;
                }
        ).when(executor).execute(any(Runnable.class));
        when(this.dataManager.getExecutorService()).thenReturn(executor);
    }
}
