package dev.codespire.objectstore;

import dev.codespire.secrets.NetworkAddresses;
import java.net.URI;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AddressGuardTest {

    private static final String PUBLIC = "192.0.2.10";

    private static final String PRIVATE = "10.0.0.7";

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "127.9.9.9", "169.254.169.254", "0.0.0.0", "::1", "::", "fe80::1", "::7f00:1",
            "64:ff9b::7f00:1", "64:ff9b::a9fe:a9fe"})
    void anAddressOfThisMachineOrLinkLocalIsRefused(String address) {
        assertThrows(ForbiddenAddressException.class, () -> httpsGuard(address).resolve("s3.example.com"));
    }

    /** Java turns the text form of a mapped address into IPv4, so this one is made of its bytes. */
    @Test
    void aMappedAddressIsJudgedByTheIpv4AddressInIt() throws UnknownHostException {
        InetAddress mappedLoopback = mapped("7f000001");
        InetAddress mappedPrivate = mapped("0a000007");
        assertTrue(NetworkAddresses.isForbidden(mappedLoopback));
        assertFalse(NetworkAddresses.isForbidden(mappedPrivate));
        assertTrue(NetworkAddresses.isPrivate(mappedPrivate));
        assertFalse(NetworkAddresses.isPrivate(mapped("c000020a")));
    }

    @Test
    void oneForbiddenAddressAmongGoodOnesRefusesTheName() {
        assertThrows(ForbiddenAddressException.class,
                () -> httpsGuard(PUBLIC, "127.0.0.1").resolve("s3.example.com"));
    }

    @Test
    void theCheckedAddressesAreTheOnesThatAreReturned() throws UnknownHostException {
        assertArrayEquals(addresses(PUBLIC, PRIVATE), httpsGuard(PUBLIC, PRIVATE).resolve("s3.example.com"));
    }

    @Test
    void plainHttpReachesOnlyPrivateAddresses() throws UnknownHostException {
        for (String address : new String[] {PRIVATE, "172.16.0.1", "192.168.1.1", "fd00::1"}) {
            assertDoesNotThrow(() -> httpGuard(address).resolve("s3.example.com"), address);
        }
        for (String address : new String[] {PUBLIC, "172.32.0.1", "2001:db8::1", "127.0.0.1"}) {
            assertThrows(ForbiddenAddressException.class, () -> httpGuard(address).resolve("s3.example.com"), address);
        }
        assertThrows(ForbiddenAddressException.class, () -> httpGuard(PRIVATE, PUBLIC).resolve("s3.example.com"));
    }

    @Test
    void aNameWithNoAddressIsUnknown() {
        UnknownHostException unknown = assertThrows(UnknownHostException.class,
                () -> new AddressGuard(false, host -> new InetAddress[0]).resolve("s3.example.com"));
        assertFalse(unknown instanceof ForbiddenAddressException);
    }

    @Test
    void theEarlyCheckRefusesWhatNoCallWouldAccept() {
        assertThrows(InvalidStoreException.class, () -> earlyCheck("https://s3.example.com", "127.0.0.1"));
        assertThrows(InvalidStoreException.class, () -> earlyCheck("https://s3.example.com", PUBLIC, "169.254.169.254"));
        assertThrows(InvalidStoreException.class, () -> earlyCheck("http://s3.example.com", PUBLIC));
        assertDoesNotThrow(() -> earlyCheck("https://s3.example.com", PUBLIC));
        assertDoesNotThrow(() -> earlyCheck("http://s3.example.com", PRIVATE));
    }

    @Test
    void theEarlyCheckLetsANamePassThatCannotBeLookedUpNow() {
        StoreAddressCheck check = new StoreAddressCheck(AddressGuardTest::noAnswer);
        assertDoesNotThrow(() -> check.requireAllowed(location("https://s3.example.com")));
    }

    /** Only the host that is called counts: the bare address of a virtual-host store may lead anywhere. */
    @Test
    void theEarlyCheckLooksUpTheHostThatIsCalled() {
        HostLookup onlyTheBucketIsPrivate = host -> addresses(host.equals("test-bucket.s3.example.com") ? PRIVATE : PUBLIC);
        StoreAddressCheck check = new StoreAddressCheck(onlyTheBucketIsPrivate);
        assertDoesNotThrow(() -> check.requireAllowed(
                new StoreLocation("http://s3.example.com", "", "test-bucket", "", false)));
        assertThrows(InvalidStoreException.class, () -> check.requireAllowed(location("http://s3.example.com")));
    }

    @Test
    void aContainerGetsAnIpv4AddressWhenThereIsOne() throws UnknownHostException {
        assertEquals(InetAddress.getByName(PRIVATE), addressFor("http", "fd00::1", PRIVATE));
        assertEquals(InetAddress.getByName(PUBLIC), addressFor("https", "2001:db8::1", PUBLIC));
        assertEquals(InetAddress.getByName("2001:db8::1"), addressFor("https", "2001:db8::1"));
    }

    @Test
    void aContainerGetsNoAddressThatACallWouldRefuse() {
        for (String[] refused : new String[][] {{"http", PUBLIC}, {"http", PRIVATE, PUBLIC}, {"http", "fd00::1"},
                {"http", "127.0.0.1"}, {"https", "169.254.169.254"}, {"https", PUBLIC, "127.0.0.1"}}) {
            ObjectStoreException failed = assertThrows(ObjectStoreException.class,
                    () -> addressFor(refused[0], Arrays.copyOfRange(refused, 1, refused.length)));
            assertEquals(StoreFault.ADDRESS_REFUSED, failed.fault(), String.join(" ", refused));
        }
    }

    @Test
    void anUnknownNameIsNotNamed() {
        ObjectStoreException failed = assertThrows(ObjectStoreException.class, () ->
                new StoreAddressCheck(AddressGuardTest::noAnswer).addressFor(URI.create("https://s3.example.com/TEST")));
        assertEquals(StoreFault.UNREACHABLE, failed.fault());
        assertFalse(failed.getMessage().contains("example"));
        assertNull(failed.getCause());
    }

    /** Without the limit it would never answer, and a drain would have to wait for it. */
    @Test
    void aLookupThatHangsEndsAsAStoreThatIsNotReached() {
        StoreAddressCheck hanging = new StoreAddressCheck(AddressGuardTest::hangs, Duration.ofMillis(50));

        ObjectStoreException failed = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            return assertThrows(ObjectStoreException.class,
                    () -> hanging.addressFor(URI.create("https://s3.example.com/TEST")));
        });
        assertEquals(StoreFault.UNREACHABLE, failed.fault());
    }

    /** A stop of the worker interrupts it, and what comes next must still see that. */
    @Test
    void anInterruptedLookupKeepsTheInterrupt() {
        StoreAddressCheck hanging = new StoreAddressCheck(AddressGuardTest::hangs, Duration.ofSeconds(20));

        Thread.currentThread().interrupt();
        ObjectStoreException failed = assertThrows(ObjectStoreException.class,
                () -> hanging.addressFor(URI.create("https://s3.example.com/TEST")));

        assertTrue(Thread.interrupted());
        assertEquals(StoreFault.UNREACHABLE, failed.fault());
    }

    private static InetAddress[] hangs(String host) {
        try {
            new CountDownLatch(1).await();
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        }
        return new InetAddress[0];
    }

    private static InetAddress addressFor(String scheme, String... answers) {
        return new StoreAddressCheck(host -> addresses(answers)).addressFor(URI.create(scheme + "://s3.example.com/TEST"));
    }

    private static InetAddress[] noAnswer(String host) throws UnknownHostException {
        throw new UnknownHostException(host);
    }

    private static void earlyCheck(String endpoint, String... answers) {
        new StoreAddressCheck(host -> addresses(answers)).requireAllowed(location(endpoint));
    }

    private static StoreLocation location(String endpoint) {
        return new StoreLocation(endpoint, "", "test-bucket", "", true);
    }

    private static AddressGuard httpsGuard(String... answers) {
        return new AddressGuard(false, host -> addresses(answers));
    }

    private static AddressGuard httpGuard(String... answers) {
        return new AddressGuard(true, host -> addresses(answers));
    }

    private static InetAddress[] addresses(String... literals) throws UnknownHostException {
        InetAddress[] found = new InetAddress[literals.length];
        for (int i = 0; i < literals.length; i++) {
            found[i] = InetAddress.getByName(literals[i]);
        }
        return found;
    }

    private static InetAddress mapped(String ipv4) throws UnknownHostException {
        return Inet6Address.getByAddress(null, HexFormat.of().parseHex("00000000000000000000ffff" + ipv4), 0);
    }
}
