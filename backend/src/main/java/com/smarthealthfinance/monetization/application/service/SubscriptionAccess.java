package com.smarthealthfinance.monetization.application.service;

import com.smarthealthfinance.identity.application.service.CurrentUserService;
import com.smarthealthfinance.identity.application.service.WorkspaceAccessGuard;
import com.smarthealthfinance.identity.domain.valueobject.UserId;
import com.smarthealthfinance.identity.domain.valueobject.WorkspaceId;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Autorização por membership (ADR-0003): a assinatura é do Workspace, qualquer membro lê (ADR-0046 §5). */
@Service
public class SubscriptionAccess {

    private final CurrentUserService currentUser;
    private final WorkspaceAccessGuard accessGuard;

    public SubscriptionAccess(CurrentUserService currentUser, WorkspaceAccessGuard accessGuard) {
        this.currentUser = currentUser;
        this.accessGuard = accessGuard;
    }

    public record Member(WorkspaceId workspaceId, UserId userId) {
    }

    /** O dono do Workspace: autor das assinaturas criadas por webhook, sem ninguém logado (ADR-0047). */
    public UserId ownerOf(WorkspaceId workspaceId) {
        return accessGuard.ownerOf(workspaceId);
    }

    /** O e-mail do pagador (do IdP), enviado só ao provedor na criação do cliente (ADR-0047 §4.1). */
    public String currentUserEmail() {
        return currentUser.requireCurrentUserEmail();
    }

    /** @throws com.smarthealthfinance.identity.application.exception.WorkspaceNotFoundException sem membership */
    public Member requireMember(UUID workspaceId) {
        WorkspaceId workspace = new WorkspaceId(workspaceId);
        UserId user = currentUser.requireCurrentUserId();
        accessGuard.requireMember(user, workspace);
        return new Member(workspace, user);
    }
}
