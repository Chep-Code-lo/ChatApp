package com.example.chatapp.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.group.dto.ContactDtos.Relationship;
import com.example.chatapp.group.dto.ContactDtos.Status;
import com.example.chatapp.group.dto.GroupEventDtos.Delivery;
import com.example.chatapp.group.entity.GroupMember.Role;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

/** Only run against a disposable local chat_group_test schema initialized from database/schema.sql. */
@EnabledIfEnvironmentVariable(named = "GROUP_TEST_PORT", matches = "[0-9]+")
@SpringBootTest(properties = {
        "spring.servlet.multipart.max-request-size=12MB",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${GROUP_TEST_PORT}/chat_group_test?connectionTimeZone=UTC",
        "spring.datasource.username=${GROUP_TEST_USER}", "spring.datasource.password=${GROUP_TEST_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=false"})
@RecordApplicationEvents
class GroupMySqlTest {
    @Autowired com.example.chatapp.call.service.RoomService rooms;
    @Autowired com.example.chatapp.call.service.CallService voiceCalls;
    @Autowired GroupService groups;
    @Autowired com.example.chatapp.auth.service.PasswordService passwords;
    @Autowired ContactService contacts;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired ApplicationEvents events;

    private List<Long> users(int count) {
        String prefix = java.util.UUID.randomUUID().toString();
        db.update("""
                INSERT INTO users (display_name, phone_number, email, password_hash, status)
                WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < ?)
                SELECT CONCAT(?, n), CONCAT('+84', LPAD(base + n, 10, '0')), CONCAT(?, n, '@example.test'), 'test', 'ACTIVE'
                FROM seq CROSS JOIN (SELECT COALESCE(MAX(id),0) AS base FROM users) u
                """, count, prefix, prefix);
        return db.queryForList("SELECT id FROM users WHERE display_name LIKE ? ORDER BY id", Long.class, prefix + "%");
    }

    @Test
    void directVoiceAndVideoShareHistoryAndSignalsStayInTheSelectedSession() {
        var ids = users(3);
        long a = ids.getFirst(), b = ids.get(1);
        var caller = session(a);
        var peer = session(b);
        var secondDevice = session(b);
        db.update("INSERT INTO conversations(type,created_by) VALUES ('DIRECT',?)",a);
        long chat = db.queryForObject("SELECT id FROM conversations WHERE created_by=?", Long.class,a);
        db.update("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)",chat,a,chat,b);
        db.update("INSERT INTO direct_conversations(conversation_id,user_low,user_high) VALUES (?,?,?)",chat,a,b);
        assertStatus(HttpStatus.NOT_FOUND, () -> rooms.start(caller,chat,"VIDEO",java.util.UUID.randomUUID()));
        contacts.respond(b,contacts.request(a,b).requestId(),Status.ACCEPTED);
        var audio = voiceCalls.create(caller,b,java.util.UUID.randomUUID());
        var otherCaller = session(a);
        assertStatus(HttpStatus.CONFLICT, () -> voiceCalls.change(otherCaller, audio.call().id(),
                com.example.chatapp.call.service.CallService.Action.CANCEL));
        voiceCalls.change(peer, audio.call().id(), com.example.chatapp.call.service.CallService.Action.ACCEPT);
        assertStatus(HttpStatus.CONFLICT, () -> voiceCalls.change(secondDevice, audio.call().id(),
                com.example.chatapp.call.service.CallService.Action.END));
        voiceCalls.change(peer, audio.call().id(), com.example.chatapp.call.service.CallService.Action.END);
        var first = rooms.start(caller,chat,"VIDEO",java.util.UUID.randomUUID());
        long id = Long.parseLong(first.roomId());
        assertStatus(HttpStatus.CONFLICT, () -> voiceCalls.create(caller,b,java.util.UUID.randomUUID()));
        var offer = new com.example.chatapp.call.service.RoomService.Signal(b,"OFFER","test-sdp");
        assertStatus(HttpStatus.NOT_FOUND, () -> rooms.signal(caller,id,offer));
        contacts.unfriend(a, b);
        assertStatus(HttpStatus.NOT_FOUND, () -> rooms.change(peer, id, "join"));
        assertStatus(HttpStatus.NOT_FOUND, () -> rooms.start(peer, chat, "VIDEO", java.util.UUID.randomUUID()));
        contacts.respond(b, contacts.request(a,b).requestId(), Status.ACCEPTED);
        rooms.change(peer,id,"join");
        assertThat(rooms.detail(secondDevice,id).selected()).isFalse();
        assertStatus(HttpStatus.CONFLICT, () -> rooms.change(secondDevice,id,"leave"));
        rooms.signal(caller,id,offer);
        assertThat(events.stream(com.example.chatapp.call.service.CallService.Delivery.class)
                .filter(delivery -> "room.signal".equals(delivery.event().type()))
                .map(com.example.chatapp.call.service.CallService.Delivery::target)).containsExactly(peer);
        rooms.change(peer,id,"leave");
        assertStatus(HttpStatus.NOT_FOUND, () -> rooms.signal(caller,id,offer));
        var history = rooms.history(b,chat,null,10).items();
        assertThat(history).extracting(row -> row.media()).containsExactlyInAnyOrder("AUDIO","VIDEO");
        assertThat(history).extracting(row -> row.callId()).doesNotHaveDuplicates();
    }

    @Test
    void activityAndRoomLifecycle() {
        var ids = users(4);
        var owner = new com.example.chatapp.common.security.CurrentUser(ids.get(0), java.util.UUID.randomUUID());
        var peer = new com.example.chatapp.common.security.CurrentUser(ids.get(1), java.util.UUID.randomUUID());
        var third = new com.example.chatapp.common.security.CurrentUser(ids.get(2), java.util.UUID.randomUUID());
        for (long person : ids.subList(1,3)) {
            var request = contacts.request(owner.userId(), person);
            assertThat(contacts.activity(person,"received",owner.userId(),null,1).items().getFirst()
                    .otherUser().userId()).isEqualTo(owner.userId());
            contacts.respond(person, request.requestId(), Status.ACCEPTED);
            assertThat(contacts.activity(person,"all",0,null,10).items().getFirst().status()).isEqualTo(Status.ACCEPTED);
        }
        var activity = contacts.activity(owner.userId(),"all",0,null,1);
        assertThat(activity.hasMore()).isTrue();
        assertThat(contacts.activity(owner.userId(),"all",0,activity.nextCursor(),1).items().getFirst().requestId())
                .isNotEqualTo(activity.items().getFirst().requestId());
        long chat = groups.create(owner.userId(), "Meeting", ids.subList(1,3), null).conversationId();
        var key = java.util.UUID.randomUUID();
        var first = rooms.start(owner,chat,"VIDEO",key);
        long id = Long.parseLong(first.roomId());
        assertThat(rooms.start(owner,chat,"VIDEO",key).roomId()).isEqualTo(first.roomId());
        assertThat(rooms.active(peer).membership()).isEqualTo("INVITED");
        assertThat(rooms.change(peer,id,"join").participants()).hasSize(2);
        assertThat(rooms.change(third,id,"join").participants()).hasSize(3);
        rooms.change(owner,id,"connected");
        assertThat(rooms.change(peer,id,"connected").status()).isEqualTo("CONNECTED");
        assertThat(rooms.change(owner,id,"leave").status()).isEqualTo("CONNECTED");
        assertThat(rooms.change(third,id,"leave").status()).isEqualTo("ENDED");
        assertThat(rooms.active(peer)).isNull();
        var entry = rooms.history(peer.userId(),chat,null,10).items().getFirst();
        assertThat(entry.media()).isEqualTo("VIDEO");
        assertThat(entry.status()).isEqualTo("ENDED");
        var audio = rooms.start(peer,chat,"AUDIO",java.util.UUID.randomUUID());
        rooms.change(owner,Long.parseLong(audio.roomId()),"decline");
        assertThat(rooms.change(third,Long.parseLong(audio.roomId()),"decline").status()).isEqualTo("REJECTED");
        assertThat(rooms.history(owner.userId(),chat,null,1).hasMore()).isTrue();
    }

    @Test
    void friendshipLifecycleAndRollback() {
        var ids = users(2);
        long a = ids.getFirst(), b = ids.getLast();
        String phone = db.queryForObject("SELECT phone_number FROM users WHERE id=?", String.class, b);
        long namesake = users(1).getFirst();
        db.update("UPDATE users SET display_name=? WHERE id=?", phone, namesake);
        assertThat(contacts.search(a, phone, null, 10).items()).extracting(item -> item.userId()).containsExactly(b);
        assertThatThrownBy(() -> contacts.search(a, "Lan", null, 10)).isInstanceOf(ApiException.class);
        tx.executeWithoutResult(status -> {
            contacts.request(a, b);
            assertThat(events.stream(Delivery.class)).isEmpty();
            status.setRollbackOnly();
        });
        assertThat(events.stream(Delivery.class)).isEmpty();
        var request = contacts.request(a, b);
        assertThat(events.stream(Delivery.class).toList().getFirst().recipients()).isEqualTo(Set.of(b));
        assertThat(contacts.search(a, phone, null, 10).items().getFirst().relationship()).isEqualTo(Relationship.REQUEST_SENT);
        assertThat(contacts.pending(b, "received", null, 10).items()).containsExactly(request);
        contacts.respond(b, request.requestId(), Status.ACCEPTED);
        assertThat(contacts.friends(a, null, null, 10).items().getFirst().userId()).isEqualTo(b);
        contacts.unfriend(a, b);
        assertThat(contacts.friends(b, null, null, 10).items()).isEmpty();
    }

    @Test
    void onlyTheRightParticipantCanRespond() {
        var ids = users(3);
        long sender = ids.get(0), receiver = ids.get(1), outsider = ids.get(2);
        assertStatus(HttpStatus.CONFLICT, () -> contacts.request(sender, sender));
        var pending = contacts.request(sender, receiver);
        long id = pending.requestId();
        assertStatus(HttpStatus.FORBIDDEN, () -> contacts.respond(sender, id, Status.ACCEPTED));
        assertStatus(HttpStatus.FORBIDDEN, () -> contacts.respond(sender, id, Status.REJECTED));
        assertStatus(HttpStatus.FORBIDDEN, () -> contacts.respond(receiver, id, Status.CANCELLED));
        assertStatus(HttpStatus.NOT_FOUND, () -> contacts.respond(outsider, id, Status.ACCEPTED));
        assertThat(contacts.pending(sender, "sent", null, 10).items()).containsExactly(pending);
        assertThat(events.stream(Delivery.class).map(d -> d.event().type())).containsExactly("friend.request.created");
    }

    @Test
    void rejectedAndCancelledRequestsCannotBeReopened() {
        var ids = users(2);
        long sender = ids.getFirst(), receiver = ids.getLast();
        long first = contacts.request(sender, receiver).requestId();
        assertThat(contacts.respond(receiver, first, Status.REJECTED).status()).isEqualTo(Status.REJECTED);
        assertThat(events.stream(Delivery.class).filter(d -> d.recipients().contains(sender))
                .map(d -> (Object) d.event().data())).containsExactly(java.util.Map.of("requestId", Long.toString(first)));
        assertThat(contacts.activity(sender, "all", 0, null, 10).items()).isEmpty();
        assertStatus(HttpStatus.CONFLICT, () -> contacts.respond(sender, first, Status.CANCELLED));
        long second = contacts.request(sender, receiver).requestId();
        assertThat(contacts.respond(sender, second, Status.CANCELLED).status()).isEqualTo(Status.CANCELLED);
        assertStatus(HttpStatus.CONFLICT, () -> contacts.respond(receiver, second, Status.ACCEPTED));
        assertThat(contacts.pending(receiver, "received", null, 10).items()).isEmpty();
        assertThat(contacts.friends(sender, null, null, 10).items()).isEmpty();
    }

    private static void assertStatus(HttpStatus expected, Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.getStatus()).isEqualTo(expected));
    }

    @Test
    void closingGroupReportsClosedForItsInviteAndHidesUnknownTokens() {
        var ids = users(3);
        long owner = ids.getFirst();
        var others = ids.subList(1, 3);
        for (long id : others) contacts.respond(id, contacts.request(owner, id).requestId(), Status.ACCEPTED);
        long group = groups.create(owner, "Closing", others, null).conversationId();
        var link = groups.createInvite(owner, group, 1);
        for (long id : others) groups.leave(id, group);
        groups.leave(owner, group);
        assertThatThrownBy(() -> groups.join(ids.getLast(), link.inviteToken()))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(error.getCode()).isEqualTo("GROUP_CLOSED");
                });
        assertStatus(HttpStatus.NOT_FOUND, () -> groups.join(ids.getLast(), "unknown"));
    }

    @Test
    void groupLifecycle() {
        var ids = users(5);
        long a = ids.get(0), b = ids.get(1), c = ids.get(2), d = ids.get(3), e = ids.get(4);
        for (long id : List.of(b, c, d)) contacts.respond(id, contacts.request(a, id).requestId(), Status.ACCEPTED);
        long group = groups.create(a, "Team", List.of(b, c), null).conversationId();
        groups.addMembers(a, group, List.of(d, d));
        assertThat(events.stream(Delivery.class).filter(x -> x.event().type().equals("group.member.added"))
                .map(Delivery::recipients)).containsExactly(Set.of(a, b, c));
        assertThat(groups.memberPage(b, group, null, 2).hasMore()).isTrue();
        assertThat(groups.rename(a, group, "Renamed").name()).isEqualTo("Renamed");
        db.update("""
                INSERT INTO files(owner_id, kind, original_name, mime_type, size_bytes, storage_key)
                VALUES (?, 'IMAGE', 'avatar.jpg', 'image/jpeg', 512, ?)
                """, a, "upload-group-" + group + ".bin");
        long file = db.queryForObject("SELECT id FROM files WHERE storage_key=?", Long.class, "upload-group-" + group + ".bin");
        assertThat(groups.setAvatar(a, group, file).avatarFileId()).isEqualTo(file);
        assertThat(db.queryForObject("SELECT status FROM files WHERE id=?", String.class, file)).isEqualTo("ATTACHED");
        groups.deleteAvatar(a, group);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM files WHERE id=?", Integer.class, file)).isZero();
        assertThat(groups.detail(a, group).avatarFileId()).isNull();
        db.update("UPDATE conversation_members SET unread_count=7 WHERE conversation_id=? AND user_id=?", group, b);
        groups.changeRole(a, group, b, Role.ADMIN);
        assertThat(groups.detail(b, group).group().unreadCount()).isEqualTo(7);
        var invite = groups.createInvite(b, group, 24);
        assertThat(groups.detail(c, group).inviteLinks()).isEmpty();
        assertThat(groups.join(e, invite.inviteToken()).created()).isTrue();
        assertThat(groups.join(e, invite.inviteToken()).created()).isFalse();
        groups.revokeInvite(a, group, invite.inviteId());
        assertStatus(HttpStatus.NOT_FOUND, () -> groups.join(e, invite.inviteToken()));
        groups.removeMember(b, group, d);
        assertThatThrownBy(() -> groups.detail(d, group)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> groups.join(d, groups.createInvite(a, group, 1).inviteToken()))
                .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getCode()).isEqualTo("FORBIDDEN"));
        groups.addMembers(a, group, List.of(d));
        groups.leave(d, group);
        assertThat(groups.transferOwnership(a, group, c).group().role()).isEqualTo(Role.ADMIN);
        assertThat(groups.detail(c, group).group().role()).isEqualTo(Role.OWNER);
        for (long id : List.of(a, b, e, c)) groups.leave(id, group);
        assertThat(db.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, group)).isEqualTo("CLOSED");
    }

    @Test
    void disablingAdminRevokesInvitesAndLastActiveOwnerCanCloseGroup() {
        var ids = users(4);
        long owner = ids.getFirst(), admin = ids.get(1), legacy = ids.get(2);
        for (long id : ids.subList(1, 3))
            contacts.respond(id, contacts.request(owner, id).requestId(), Status.ACCEPTED);
        long group = groups.create(owner, "Archive", ids.subList(1, 3), null).conversationId();
        groups.changeRole(owner, group, admin, Role.ADMIN);
        var invite = groups.createInvite(admin, group, 1);
        var encoder = new org.springframework.security.crypto.argon2.Argon2PasswordEncoder(16, 32, 1, 65536, 3);
        String password = "DemoPass123";
        db.update("UPDATE users SET password_hash=? WHERE id=?", encoder.encode(password), admin);
        passwords.deactivate(session(admin), password);
        assertThat(db.queryForObject("""
                SELECT left_reason FROM conversation_members WHERE user_id=? AND conversation_id=?
                """, String.class, admin, group)).isEqualTo("LEFT");
        assertStatus(HttpStatus.NOT_FOUND, () -> groups.join(ids.getLast(), invite.inviteToken()));
        db.update("UPDATE users SET status='DISABLED' WHERE id=?", legacy);
        assertThat(groups.detail(owner, group).members()).hasSize(1);
        assertThat(groups.memberPage(owner, group, null, 10).items()).hasSize(1);
        db.update("UPDATE conversation_members SET joined_at=UTC_TIMESTAMP(3)+INTERVAL 1 SECOND WHERE conversation_id=? AND user_id=?",
                group, owner);
        groups.leave(owner, group);
        assertThat(db.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, group)).isEqualTo("CLOSED");
    }

    @Test
    void connectedRoomDoesNotAcceptAnExpiredInvitationViaJoinOrStart() {
        var ids = users(3);
        var owner = session(ids.getFirst());
        var peer = session(ids.get(1));
        var late = session(ids.get(2));
        for (long id : ids.subList(1, 3))
            contacts.respond(id, contacts.request(owner.userId(), id).requestId(), Status.ACCEPTED);
        long group = groups.create(owner.userId(), "Meeting", ids.subList(1, 3), null).conversationId();
        long room = Long.parseLong(rooms.start(owner, group, "AUDIO", java.util.UUID.randomUUID()).roomId());
        rooms.change(peer, room, "join");
        rooms.change(owner, room, "connected");
        rooms.change(peer, room, "connected");
        db.update("UPDATE call_rooms SET created_at=UTC_TIMESTAMP(3)-INTERVAL 31 SECOND WHERE id=?", room);
        assertThat(rooms.active(late)).isNull();
        assertThat(rooms.detail(late, room).membership()).isEqualTo("EXPIRED");
        assertThatThrownBy(() -> rooms.change(late, room, "join")).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.getCode()).isEqualTo("INVITATION_EXPIRED"));
        assertThatThrownBy(() -> rooms.start(late, group, "AUDIO", java.util.UUID.randomUUID()))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.getCode()).isEqualTo("INVITATION_EXPIRED"));
        assertThat(rooms.change(peer, room, "join").participants()).hasSize(2);
        assertThat(rooms.change(owner, room, "leave").status()).isEqualTo("ENDED");
    }

    @Test
    void transferAndDeactivationSerializeOnRecipient() throws Exception {
        var ids = users(3);
        long owner = ids.getFirst(), target = ids.get(1);
        for (long id : ids.subList(1, 3))
            contacts.respond(id, contacts.request(owner, id).requestId(), Status.ACCEPTED);
        long group = groups.create(owner, "Transfer", ids.subList(1, 3), null).conversationId();
        var encoder = new org.springframework.security.crypto.argon2.Argon2PasswordEncoder(16, 32, 1, 65536, 3);
        String password = "DemoPass123";
        db.update("UPDATE users SET password_hash=? WHERE id IN (?,?)", encoder.encode(password), owner, target);
        var first = session(owner);
        var second = session(target);
        assertStatus(HttpStatus.CONFLICT, () -> passwords.deactivate(first, password));
        var outcome = race(() -> groups.transferOwnership(owner, group, target), () -> {
            passwords.deactivate(second, password);
            return null;
        });
        assertThat(outcome).containsOnlyOnce("OK").containsAnyOf("OWNER_MUST_TRANSFER", "VALIDATION_ERROR");
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM conversation_members m JOIN users u ON u.id=m.user_id
                WHERE m.conversation_id=? AND m.role='OWNER' AND m.left_at IS NULL AND u.status='ACTIVE'
                """, Integer.class, group)).isEqualTo(1);
    }

    private com.example.chatapp.common.security.CurrentUser session(long user) {
        var id = java.util.UUID.randomUUID();
        db.update("""
                INSERT INTO auth_sessions(id,user_id,refresh_token_hash,expires_at)
                VALUES (?,?,SHA2(?,256),UTC_TIMESTAMP(3) + INTERVAL 1 DAY)
                """, id.toString(), user, id.toString());
        return new com.example.chatapp.common.security.CurrentUser(user, id);
    }

    @Test
    void oppositeRequestsCreateOnlyOnePendingPair() throws Exception {
        var ids = users(2);
        long a = ids.getFirst(), b = ids.getLast();
        assertThat(race(() -> contacts.request(a, b), () -> contacts.request(b, a)))
                .containsExactlyInAnyOrder("OK", "CONFLICT");
    }

    @Test
    void simultaneousJoinsCannotTakeTheSameLastPlace() throws Exception {
        var ids = users(257);
        long owner = ids.getFirst();
        db.update("INSERT INTO friendships(user_low,user_high) SELECT ?,id FROM users WHERE id BETWEEN ? AND ?",
                owner, ids.get(1), ids.get(254));
        long group = groups.create(owner, "Full", ids.subList(1, 255), null).conversationId();
        String token = groups.createInvite(owner, group, 24).inviteToken();
        assertThat(race(() -> groups.join(ids.get(255), token), () -> groups.join(ids.get(256), token)))
                .containsExactlyInAnyOrder("OK", "GROUP_FULL");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM conversation_members WHERE conversation_id=? AND left_at IS NULL",
                Integer.class, group)).isEqualTo(256);
    }

    private List<String> race(Supplier<?> first, Supplier<?> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var left = executor.submit(() -> call(barrier, first));
            var right = executor.submit(() -> call(barrier, second));
            return List.of(left.get(30, TimeUnit.SECONDS), right.get(30, TimeUnit.SECONDS));
        }
    }

    private String call(CyclicBarrier barrier, Supplier<?> operation) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try {
            operation.get();
            return "OK";
        } catch (ApiException error) {
            return error.getCode();
        }
    }
}
