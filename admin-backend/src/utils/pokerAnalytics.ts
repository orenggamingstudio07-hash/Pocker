import { PlayerHandHistory, PokerUser, WalletTransaction } from '../models/GameModels';

export interface CanonicalPokerHand {
  gameId: string;
  tableId: string;
  tableName: string;
  variant: string;
  handNumber: number;
  smallBlind: number;
  bigBlind: number;
  pot: number;
  rake: number;
  communityCards: string[];
  winningHand: string;
  winnerPlayerId: string;
  winnerNames: string[];
  playerCount: number;
  participants: any[];
  finishedAt: Date;
  hasBot: boolean;
  matchType: 'REAL_VS_REAL' | 'REAL_VS_BOT';
  winnerIsBot: boolean;
  gameProfit: number;
}

export function isBotIdentity(playerId?: string | null, username?: string | null, email?: string | null): boolean {
  const pid = String(playerId || '');
  const uname = String(username || '').toLowerCase();
  const mail = String(email || '').toLowerCase();
  return (
    pid.startsWith('BOT_') ||
    uname.startsWith('bot_') ||
    mail.endsWith('@bot.poker.local')
  );
}

export async function loadBotUserIds(): Promise<Set<string>> {
  const bots = await PokerUser.find({
    $or: [{ username: /^bot_/i }, { email: /@bot\.poker\.local$/i }],
  })
    .select('_id username email')
    .lean();
  const ids = new Set<string>();
  for (const b of bots as any[]) {
    if (b._id) {
      const idStr = b._id.sub_type === 4 && typeof b._id.toUUID === 'function'
        ? b._id.toUUID().toHexString()
        : String(b._id);
      ids.add(idStr.toLowerCase());
    }
  }
  return ids;
}

export async function loadCanonicalPokerHands(filter: Record<string, any> = {}): Promise<CanonicalPokerHand[]> {
  const [rows, botIds] = await Promise.all([
    PlayerHandHistory.find(filter).sort({ finishedAt: -1 }).lean(),
    loadBotUserIds(),
  ]);

  const byHandKey = new Map<string, any>();
  for (const row of rows as any[]) {
    if (!row.tableId || !row.handNumber) continue;
    const key = `${row.tableId}:${row.handNumber}`;
    if (!byHandKey.has(key)) {
      byHandKey.set(key, row);
    }
  }

  const gameIds = Array.from(byHandKey.keys());
  const txs = gameIds.length > 0
    ? await WalletTransaction.find({
        gameId: { $in: gameIds },
        transactionType: { $in: ['PLATFORM_RAKE', 'BOT_HOUSE_WIN', 'BOT_HOUSE_LOSS'] },
      }).lean()
    : [];

  const txMap = new Map<string, { rake: number; botWin: number; botLoss: number }>();
  for (const tx of txs as any[]) {
    if (!tx.gameId) continue;
    const cur = txMap.get(tx.gameId) || { rake: 0, botWin: 0, botLoss: 0 };
    const amt = Math.abs(parseFloat(String(tx.amount || 0)) || 0);
    if (tx.transactionType === 'PLATFORM_RAKE') cur.rake += amt;
    else if (tx.transactionType === 'BOT_HOUSE_WIN') cur.botWin += amt;
    else if (tx.transactionType === 'BOT_HOUSE_LOSS') cur.botLoss += amt;
    txMap.set(tx.gameId, cur);
  }

  const hands: CanonicalPokerHand[] = [];
  for (const [gameId, row] of byHandKey.entries()) {
    const participants: any[] = Array.isArray(row.participants) ? row.participants : [];
    const hasBot = participants.some(
      (p) =>
        isBotIdentity(p.playerId, p.username) ||
        botIds.has(String(p.playerId || '').toLowerCase())
    );
    const matchType: 'REAL_VS_REAL' | 'REAL_VS_BOT' = hasBot ? 'REAL_VS_BOT' : 'REAL_VS_REAL';

    const winnerParticipant = participants.find((p) => p.outcome === 'WON' || p.outcome === 'SPLIT');
    const winnerIsBot = Boolean(
      winnerParticipant &&
        (isBotIdentity(winnerParticipant.playerId, winnerParticipant.username) ||
          botIds.has(String(winnerParticipant.playerId || '').toLowerCase()))
    );

    const t = txMap.get(gameId);
    const rake = t ? t.rake : Number(row.rakeAmount || 0);
    const gameProfit = t ? t.rake + t.botWin - t.botLoss : rake;

    const rawCount = participants.length || Number(row.playerCount || 0);
    const playerCount = rawCount >= 5 ? 6 : rawCount <= 2 ? 2 : rawCount;

    hands.push({
      gameId,
      tableId: String(row.tableId),
      tableName: row.tableName || 'Poker Table',
      variant: String(row.variant || 'TEXAS_HOLDEM').toUpperCase(),
      handNumber: Number(row.handNumber || 0),
      smallBlind: Number(row.smallBlind || 10),
      bigBlind: Number(row.bigBlind || 20),
      pot: Number(row.potAmount || 0),
      rake: Math.round(rake * 100) / 100,
      communityCards: Array.isArray(row.communityCards) ? row.communityCards : [],
      winningHand: row.handDescription || '',
      winnerPlayerId: winnerParticipant?.playerId || (row.winnerNames?.[0] || 'N/A'),
      winnerNames: Array.isArray(row.winnerNames) ? row.winnerNames : [],
      playerCount,
      participants,
      finishedAt: row.finishedAt ? new Date(row.finishedAt) : new Date(),
      hasBot,
      matchType,
      winnerIsBot,
      gameProfit: Math.round(gameProfit * 100) / 100,
    });
  }

  return hands;
}
