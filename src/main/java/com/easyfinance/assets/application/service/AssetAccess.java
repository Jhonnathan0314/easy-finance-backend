package com.easyfinance.assets.application.service;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.domain.AssetRules;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;

/** Authorization of the assets: read = any active member; write = ADMIN (any asset) or the owner MEMBER of an INDIVIDUAL asset; an archived account is read-only. */
@Service
public class AssetAccess {

    public static final String OPERATION_NOT_ALLOWED = "ASSET_OPERATION_NOT_ALLOWED";

    public record Actor(long participantId, long userId, boolean admin) {
    }

    private final LiquidityContext ctx;
    private final AssetRepositoryPort repository;

    public AssetAccess(LiquidityContext ctx, AssetRepositoryPort repository) {
        this.ctx = ctx;
        this.repository = repository;
    }

    public Actor reader(long accountId) {
        return actor(ctx.reader(accountId));
    }

    public Actor writer(long accountId) {
        return actor(ctx.writer(accountId));
    }

    private Actor actor(AccountAccess access) {
        return new Actor(access.membership().participantId(), ctx.user().userId(), access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN);
    }

    public static NotFoundException notFound() {
        return new NotFoundException("ASSET_NOT_FOUND", "Asset was not found.");
    }

    public AssetRow visible(long accountId, long assetId) {
        return repository.findAsset(accountId, assetId).orElseThrow(AssetAccess::notFound);
    }

    /** Locks the asset FOR UPDATE (after the account / idempotency locks). */
    public AssetRow locked(long accountId, long assetId) {
        return repository.lockAsset(accountId, assetId).orElseThrow(AssetAccess::notFound);
    }

    public static void requireManage(Actor actor, AssetRow asset) {
        if (!AssetRules.canManage(actor.admin(), actor.participantId(), asset.scope(), asset.ownerParticipantId())) {
            throw new ForbiddenOperationException(OPERATION_NOT_ALLOWED, "Only an administrator, or the owner of an individual asset, can manage this asset.");
        }
    }
}
