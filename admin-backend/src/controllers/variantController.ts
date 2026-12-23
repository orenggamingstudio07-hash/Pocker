import { Request, Response } from 'express';
import { loadCanonicalPokerHands } from '../utils/pokerAnalytics';

export async function getVariantMetrics(req: Request, res: Response): Promise<void> {
  try {
    const { variantId } = req.params;
    const vId = String(variantId || '').toUpperCase();

    // Query filters
    const filterMatchType = String(req.query.matchType || 'ALL').toUpperCase(); // ALL | REAL_VS_REAL | REAL_VS_BOT
    const filterPlayerCount = String(req.query.playerCount || 'ALL').toUpperCase(); // ALL | 2 | 6
    const limit = Math.min(100, Math.max(1, parseInt(String(req.query.limit || '50'), 10) || 50));

    let filterRegex: RegExp;
    if (vId.includes('HOLDEM') || vId.includes('TEXAS')) {
      filterRegex = /HOLDEM|TEXAS/i;
    } else if (vId.includes('OMAHA')) {
      filterRegex = /OMAHA/i;
    } else if (vId.includes('PINEAPPLE')) {
      filterRegex = /PINEAPPLE/i;
    } else if (vId === 'DRAW_RAZZ') {
      filterRegex = /DRAW|FIVE_CARD|RAZZ/i;
    } else if (vId.includes('DRAW') || vId.includes('FIVE_CARD')) {
      filterRegex = /DRAW|FIVE_CARD/i;
    } else if (vId.includes('RAZZ')) {
      filterRegex = /RAZZ/i;
    } else {
      filterRegex = new RegExp(vId, 'i');
    }

    const now = new Date();
    const istOffsetMs = 5.5 * 60 * 60 * 1000;
    const istNow = new Date(now.getTime() + istOffsetMs);
    const todayStart = new Date(
      Date.UTC(istNow.getUTCFullYear(), istNow.getUTCMonth(), istNow.getUTCDate(), 0, 0, 0, 0) - istOffsetMs
    );
    const past24h = new Date(Date.now() - 24 * 60 * 60 * 1000);

    const canonicalHands = await loadCanonicalPokerHands({ variant: filterRegex });
    const totalToday = canonicalHands.filter((h) => h.finishedAt >= todayStart).length;
    const total24h = canonicalHands.filter((h) => h.finishedAt >= past24h).length;
    const totalAllTime = canonicalHands.length;

    const outcomeBreakdown = {
      WON: 0,
      DROPPED: 0,
      LOST: 0,
      WRONG_DECLARED: 0,
    };

    let totalRvrProfit = 0;
    let totalRvbProfit = 0;
    let rvrMatchesCount = 0;
    let rvbMatchesCount = 0;
    let twoPlayerMatchesCount = 0;
    let sixPlayerMatchesCount = 0;

    const enrichedMatches = canonicalHands.map((h) => {
      if (h.matchType === 'REAL_VS_REAL') {
        rvrMatchesCount++;
        totalRvrProfit += h.gameProfit;
      } else {
        rvbMatchesCount++;
        totalRvbProfit += h.gameProfit;
      }

      if (h.playerCount === 2) twoPlayerMatchesCount++;
      else if (h.playerCount === 6) sixPlayerMatchesCount++;

      for (const p of h.participants) {
        const s = String(p.outcome || '').toUpperCase();
        if (s === 'WON' || s === 'SPLIT') outcomeBreakdown.WON++;
        else if (s === 'FOLDED' || s === 'FOLD' || s === 'DROPPED') outcomeBreakdown.DROPPED++;
        else outcomeBreakdown.LOST++;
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
        durationSeconds: 0,
        winnerPlayerId: h.winnerPlayerId,
        winnerNames: h.winnerNames,
        winnerIsBot: h.winnerIsBot,
        winningHand: h.winningHand,
        pot: h.pot,
        rake: h.rake,
        communityCards: h.communityCards,
        matchType: h.matchType,
        playerCount: h.playerCount,
        gameProfit: h.gameProfit,
        players: h.participants,
      };
    });

    const totalProfit = totalRvrProfit + totalRvbProfit;

    let filteredMatches = enrichedMatches;
    if (filterMatchType === 'REAL_VS_REAL') {
      filteredMatches = filteredMatches.filter((m) => m.matchType === 'REAL_VS_REAL');
    } else if (filterMatchType === 'REAL_VS_BOT') {
      filteredMatches = filteredMatches.filter((m) => m.matchType === 'REAL_VS_BOT');
    }
    if (filterPlayerCount === '2') {
      filteredMatches = filteredMatches.filter((m) => m.playerCount === 2);
    } else if (filterPlayerCount === '6') {
      filteredMatches = filteredMatches.filter((m) => m.playerCount === 6);
    }

    const recentMatches = filteredMatches.slice(0, limit);

    res.json({
      success: true,
      variantId: vId,
      financials: {
        totalProfit: Math.round(totalProfit * 100) / 100,
        realVsRealProfit: Math.round(totalRvrProfit * 100) / 100,
        realVsBotProfit: Math.round(totalRvbProfit * 100) / 100,
        realVsRealMatchesCount: rvrMatchesCount,
        realVsBotMatchesCount: rvbMatchesCount,
        twoPlayerMatchesCount,
        sixPlayerMatchesCount,
        totalMatchesCount: canonicalHands.length,
      },
      metrics: {
        totalToday,
        total24h,
        totalAllTime,
        avgDurationSeconds: 0,
        outcomeBreakdown,
      },
      activeFilters: {
        matchType: filterMatchType,
        playerCount: filterPlayerCount,
      },
      recentMatches,
    });
  } catch (err: any) {
    res.status(500).json({ success: false, message: err.message });
  }
}
