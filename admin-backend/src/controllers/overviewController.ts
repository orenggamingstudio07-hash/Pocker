import { Request, Response } from 'express';
import axios from 'axios';
import { WalletTransaction, PokerTable } from '../models/GameModels';
import { AuditLog } from '../models/AuditLog';
import { ENV } from '../config/env';
import { AdminAuthRequest } from '../middleware/authMiddleware';
import { loadCanonicalPokerHands } from '../utils/pokerAnalytics';

let isDrainingState = false;

export async function getOverviewMetrics(req: Request, res: Response): Promise<void> {
  try {
    // 1. Fetch system diagnostics from Spring Boot Game Service (if online)
    let systemDiagnostics: any = {
      liveTables: 0,
      activeTables: 0,
      matchmakingQueueSize: 0,
      isDraining: false,
      uptimeSeconds: 0,
      usedMemoryMb: 0,
      totalMemoryMb: 0,
      serverInstanceId: 'game-node-1',
    };

    try {
      const resp = await axios.get(`${ENV.GAME_SERVICE_URL}/api/admin/diagnostics`, {
        headers: { 'X-Admin-Key': ENV.ADMIN_API_KEY },
        timeout: 2500,
      });
      if (resp.data) {
        systemDiagnostics = resp.data;
      }
    } catch {
      // Fallback if game service is unreachable or restarting
    }

    // 2. Compute Today's (from IST midnight 00:00:00) analytics from MongoDB
    const now = new Date();
    const istOffsetMs = 5.5 * 60 * 60 * 1000;
    const istNow = new Date(now.getTime() + istOffsetMs);
    const todayStart = new Date(
      Date.UTC(istNow.getUTCFullYear(), istNow.getUTCMonth(), istNow.getUTCDate(), 0, 0, 0, 0) - istOffsetMs
    );

    // Total games from canonical poker hand history + wallet transactions for Today
    const [canonicalHands, todayTxs] = await Promise.all([
      loadCanonicalPokerHands(),
      WalletTransaction.find({
        createdAt: { $gte: todayStart },
        status: 'SUCCESS',
      }).lean(),
    ]);

    const totalGamesAllTime = canonicalHands.length;
    const todayHands = canonicalHands.filter((h) => h.finishedAt >= todayStart);
    const totalGamesToday = todayHands.length;

    let totalWagersToday = 0;
    let totalPayoutsToday = 0;
    let platformRakeToday = 0;
    let botHouseWinToday = 0;
    let botHouseLossToday = 0;
    const variantWagersToday: Record<string, number> = {
      TEXAS_HOLDEM: 0,
      OMAHA: 0,
      PINEAPPLE: 0,
      FIVE_CARD_DRAW: 0,
      RAZZ: 0,
    };

    todayTxs.forEach((item: any) => {
      const type = String(item.transactionType || '').toUpperCase();
      const amt = Math.abs(parseFloat(String(item.amount || 0)) || 0);
      const desc = String(item.description || '').toUpperCase();
      const metaVariant = String(item.metadata?.variant || '').toUpperCase();

      if (type === 'GAME_ENTRY' || type === 'GAME_ENTRY_STAKE' || type === 'REBUY' || type === 'DEBIT') {
        totalWagersToday += amt;
        if (metaVariant && variantWagersToday[metaVariant] !== undefined) {
          variantWagersToday[metaVariant] += amt;
        } else if (desc.includes('OMAHA')) variantWagersToday.OMAHA += amt;
        else if (desc.includes('PINEAPPLE')) variantWagersToday.PINEAPPLE += amt;
        else if (desc.includes('DRAW')) variantWagersToday.FIVE_CARD_DRAW += amt;
        else if (desc.includes('RAZZ')) variantWagersToday.RAZZ += amt;
        else if (desc.includes('HOLDEM') || desc.includes('BUY-IN') || desc.includes('REBUY')) variantWagersToday.TEXAS_HOLDEM += amt;
      } else if (type === 'TABLE_CASH_OUT' || type === 'GAME_WIN' || type === 'GAME_ENTRY_REFUND' || type === 'CREDIT') {
        totalPayoutsToday += amt;
      } else if (type === 'PLATFORM_RAKE') {
        platformRakeToday += amt;
      } else if (type === 'BOT_HOUSE_WIN') {
        botHouseWinToday += amt;
      } else if (type === 'BOT_HOUSE_LOSS') {
        botHouseLossToday += amt;
      }
    });

    const grossGamingRevenueToday = platformRakeToday + botHouseWinToday - botHouseLossToday;

    let globalRvrProfit = 0;
    let globalRvbProfit = 0;
    let globalRvrCount = 0;
    let globalRvbCount = 0;

    const variantDistribution: Record<string, number> = {
      TEXAS_HOLDEM: 0,
      OMAHA: 0,
      PINEAPPLE: 0,
      FIVE_CARD_DRAW: 0,
      RAZZ: 0,
    };
    const variantAllTime: Record<string, number> = {
      TEXAS_HOLDEM: 0,
      OMAHA: 0,
      PINEAPPLE: 0,
      FIVE_CARD_DRAW: 0,
      RAZZ: 0,
    };

    const enrichedAllGames = canonicalHands.map((h) => {
      if (!h.hasBot) {
        globalRvrProfit += h.gameProfit;
        globalRvrCount++;
      } else {
        globalRvbProfit += h.gameProfit;
        globalRvbCount++;
      }

      if (variantAllTime[h.variant] !== undefined) {
        variantAllTime[h.variant]++;
      }
      if (h.finishedAt >= todayStart && variantDistribution[h.variant] !== undefined) {
        variantDistribution[h.variant]++;
      }

      return {
        _id: h.gameId,
        gameId: h.gameId,
        tableId: h.tableId,
        tableName: h.tableName,
        rulesetId: h.variant,
        status: 'COMPLETED',
        startedAt: h.finishedAt,
        finishedAt: h.finishedAt,
        winnerPlayerId: h.winnerPlayerId,
        winnerNames: h.winnerNames,
        winningHand: h.winningHand,
        pot: h.pot,
        rake: h.rake,
        communityCards: h.communityCards,
        players: h.participants,
        matchType: h.matchType,
        playerCount: h.playerCount,
        winnerIsBot: h.winnerIsBot,
        gameProfit: h.gameProfit,
      };
    });

    const globalTotalProfit = globalRvrProfit + globalRvbProfit;

    // 4. Recent completed matches feed (enriched with P&L)
    const recentGames = enrichedAllGames.slice(0, 15);

    let liveTables = systemDiagnostics.liveTables || 0;
    let activeTables = systemDiagnostics.activeTables || 0;
    if (liveTables === 0) {
      liveTables = await PokerTable.countDocuments({ gameMode: { $ne: 'TOURNAMENT' }, status: { $in: ['PLAYING', 'WAITING', 'IN_PROGRESS'] } });
      activeTables = await PokerTable.countDocuments({ gameMode: { $ne: 'TOURNAMENT' }, status: 'PLAYING' });
    }

    res.json({
      success: true,
      telemetry: {
        activePlayersCCU: liveTables * 2 + (systemDiagnostics.matchmakingQueueSize || 0),
        liveTables,
        activeTables,
        queueSize: systemDiagnostics.matchmakingQueueSize || 0,
        isDraining: isDrainingState || Boolean(systemDiagnostics.isDraining),
        uptimeSeconds: systemDiagnostics.uptimeSeconds || Math.round(process.uptime()),
        usedMemoryMb: systemDiagnostics.usedMemoryMb || Math.round(process.memoryUsage().heapUsed / 1048576),
        totalMemoryMb: systemDiagnostics.totalMemoryMb || Math.round(process.memoryUsage().heapTotal / 1048576),
        serverInstanceId: systemDiagnostics.serverInstanceId || 'poker-node-1',
      },
      kpis: {
        totalGamesToday,
        totalGames24h: totalGamesToday,
        totalGamesAllTime,
        totalWagersToday: Number(totalWagersToday.toFixed(2)),
        totalWagers24h: Number(totalWagersToday.toFixed(2)),
        totalPayoutsToday: Number(totalPayoutsToday.toFixed(2)),
        totalPayouts24h: Number(totalPayoutsToday.toFixed(2)),
        grossGamingRevenue: Number(grossGamingRevenueToday.toFixed(2)),
        platformRake: Number(platformRakeToday.toFixed(2)),
        totalProfit: Number(globalTotalProfit.toFixed(2)),
        realVsRealProfit: Number(globalRvrProfit.toFixed(2)),
        realVsBotProfit: Number(globalRvbProfit.toFixed(2)),
        realVsRealMatchesCount: globalRvrCount,
        realVsBotMatchesCount: globalRvbCount,
      },
      variantDistribution,
      variantAllTime,
      variantWagersToday,
      variantWagers24h: variantWagersToday,
      recentGames,
    });
  } catch (err: any) {
    res.status(500).json({ success: false, message: err.message });
  }
}

export async function toggleNodeDrain(req: AdminAuthRequest, res: Response): Promise<void> {
  try {
    const { drain } = req.body;
    const shouldDrain = Boolean(drain);

    let backendData: any = null;
    try {
      const resp = await axios.post(
        `${ENV.GAME_SERVICE_URL}/api/admin/drain?drain=${shouldDrain}`,
        {},
        {
          headers: { 'X-Admin-Key': ENV.ADMIN_API_KEY },
          timeout: 3000,
        }
      );
      backendData = resp.data;
    } catch (netErr: any) {
      console.warn('Game service drain endpoint notification:', netErr.message);
    }

    isDrainingState = shouldDrain;

    if (req.adminUser) {
      await AuditLog.create({
        adminId: req.adminUser.id,
        adminUsername: req.adminUser.username,
        action: shouldDrain ? 'NODE_DRAIN_ENABLE' : 'NODE_DRAIN_DISABLE',
        resource: 'SERVER_LIFECYCLE',
        details: backendData || { isDraining: shouldDrain, localManaged: true },
      });
    }

    res.json({
      success: true,
      message: shouldDrain
        ? 'Node drain initiated: accepting no new tables; active tables will finish.'
        : 'Node drain cancelled; node accepting traffic normally.',
      data: backendData || { isDraining: shouldDrain },
    });
  } catch (err: any) {
    res.status(500).json({ success: false, message: err.message });
  }
}
