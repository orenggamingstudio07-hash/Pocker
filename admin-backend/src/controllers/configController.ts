import { Request, Response } from 'express';
import mongoose, { Schema } from 'mongoose';
import { AuditLog } from '../models/AuditLog';
import { PlatformFeatureFlags } from '../models/GameModels';
import { AdminAuthRequest } from '../middleware/authMiddleware';

const RulesetConfigSchema = new Schema(
  {
    _id: { type: String },
    updatedAt: { type: Date, default: Date.now },
    updatedBy: { type: String },
  },
  { collection: 'ruleset_configs', timestamps: false, strict: false }
);
const RulesetConfig = mongoose.models.RulesetConfig || mongoose.model('RulesetConfig', RulesetConfigSchema);

// Default poker config parameters (synced with MongoDB ruleset_configs on update)
const DEFAULT_CONFIGS: Record<string, any> = {
  TEXAS_HOLDEM: {
    variantName: "No-Limit Texas Hold'em",
    smallBlind: 10,
    bigBlind: 20,
    minBuyIn: 200,
    maxBuyIn: 2000,
    turnTimeoutSeconds: 30,
    timeBankSeconds: 15,
    rakePercentage: 15.0,
    rakeCap: 60,
    maxPlayers: 10,
    enabledStakeTiers: [10, 20, 50, 100, 250, 500],
  },
  OMAHA: {
    variantName: 'No-Limit Omaha',
    smallBlind: 10,
    bigBlind: 20,
    minBuyIn: 200,
    maxBuyIn: 2000,
    turnTimeoutSeconds: 20,
    timeBankSeconds: 15,
    rakePercentage: 15.0,
    rakeCap: 50,
    maxPlayers: 10,
    enabledStakeTiers: [10, 20, 50, 100, 250, 500],
  },
  PINEAPPLE: {
    variantName: 'Pineapple (Pre-Flop Discard)',
    smallBlind: 10,
    bigBlind: 20,
    minBuyIn: 200,
    maxBuyIn: 2000,
    turnTimeoutSeconds: 20,
    timeBankSeconds: 15,
    rakePercentage: 15.0,
    rakeCap: 50,
    maxPlayers: 10,
    enabledStakeTiers: [10, 20, 50, 100, 250, 500],
  },
  FIVE_CARD_DRAW: {
    variantName: '5-Card Draw',
    smallBlind: 10,
    bigBlind: 20,
    minBuyIn: 200,
    maxBuyIn: 2000,
    turnTimeoutSeconds: 20,
    timeBankSeconds: 15,
    rakePercentage: 15.0,
    rakeCap: 50,
    maxPlayers: 6,
    enabledStakeTiers: [10, 20, 50, 100, 250, 500],
  },
  RAZZ: {
    variantName: '7-Card Stud Razz (Fixed Limit)',
    smallBlind: 10,
    bigBlind: 20,
    ante: 2,
    minBuyIn: 200,
    maxBuyIn: 2000,
    turnTimeoutSeconds: 20,
    timeBankSeconds: 15,
    rakePercentage: 15.0,
    rakeCap: 50,
    maxPlayers: 7,
    enabledStakeTiers: [10, 20, 50, 100, 250, 500],
  },
  // Legacy / Rummy aliases for cross-compatibility
  POINTS_13: {
    variantName: 'Points Rummy (13 Cards)',
    cardsPerPlayer: 13,
    turnTimeoutSeconds: 15,
    extraTimeSeconds: 10,
    declareTimeoutSeconds: 30,
    firstDropPenalty: 20,
    middleDropPenalty: 40,
    wrongDeclarePenalty: 80,
    rakePercentage: 10.0,
    enabledStakeTiers: [0.05, 0.1, 0.25, 0.5, 1, 2, 5, 10, 25, 50],
  },
  DEALS_2: {
    variantName: 'Deals Rummy (Best of 2)',
    totalDeals: 2,
    cardsPerPlayer: 13,
    turnTimeoutSeconds: 15,
    declareTimeoutSeconds: 30,
    interDealCountdownSeconds: 5,
    firstDropPenalty: 20,
    middleDropPenalty: 40,
    wrongDeclarePenalty: 80,
    rakePercentage: 10.0,
  },
  POOL_101: {
    variantName: 'Pool Rummy (101 Pool)',
    eliminationThreshold: 101,
    cardsPerPlayer: 13,
    turnTimeoutSeconds: 15,
    firstDropPenalty: 20,
    middleDropPenalty: 40,
    wrongDeclarePenalty: 80,
    rejoinAllowed: true,
    rejoinMaxScore: 79,
    rakePercentage: 10.0,
  },
};

const liveOverrides: Record<string, any> = {};

const POKER_VARIANTS = ['TEXAS_HOLDEM', 'OMAHA', 'PINEAPPLE', 'FIVE_CARD_DRAW', 'RAZZ'];

export async function getRulesetConfigs(req: Request, res: Response): Promise<void> {
  const savedDocs = await RulesetConfig.find({ _id: { $in: POKER_VARIANTS } }).lean();
  const savedByKey: Record<string, any> = {};
  for (const doc of savedDocs as any[]) {
    if (doc?._id) {
      const { _id, __v, updatedAt, updatedBy, ...rest } = doc;
      savedByKey[String(_id)] = rest;
    }
  }
  const merged: Record<string, any> = {};
  for (const key of POKER_VARIANTS) {
    const val = DEFAULT_CONFIGS[key];
    if (val) {
      merged[key] = { ...val, ...(savedByKey[key] || {}), ...(liveOverrides[key] || {}) };
    }
  }
  res.json({ success: true, configs: merged });
}

export async function updateRulesetConfig(req: AdminAuthRequest, res: Response): Promise<void> {
  try {
    const { variantId } = req.params;
    const vId = String(variantId || '').toUpperCase();
    const updates = req.body;

    if (!DEFAULT_CONFIGS[vId]) {
      res.status(404).json({ success: false, message: `Unknown variant ruleset: ${variantId}` });
      return;
    }

    liveOverrides[vId] = { ...(liveOverrides[vId] || {}), ...updates };
    await RulesetConfig.findOneAndUpdate(
      { _id: vId },
      {
        $set: {
          ...updates,
          updatedAt: new Date(),
          updatedBy: req.adminUser?.username || 'SYSTEM',
        },
        $setOnInsert: { _id: vId },
      },
      { upsert: true, new: true }
    );

    // Record audit log
    await AuditLog.create({
      adminId: String(req.adminUser?.id || req.adminUser?.username || 'SYSTEM'),
      adminUsername: req.adminUser?.username || 'SYSTEM',
      action: 'UPDATE_RULESET_CONFIG',
      resource: `ruleset:${vId}`,
      details: { updates },
      ipAddress: req.ip,
    });

    res.json({
      success: true,
      message: `Updated configuration for ${vId}`,
      config: { ...DEFAULT_CONFIGS[vId], ...liveOverrides[vId] },
    });
  } catch (err: any) {
    res.status(500).json({ success: false, message: err.message });
  }
}

export async function getFeatureFlags(_req: Request, res: Response): Promise<void> {
  try {
    const doc = await PlatformFeatureFlags.findById('global').lean();
    res.json({
      success: true,
      features: {
        tournamentsEnabled: doc ? doc.tournamentsEnabled !== false : true,
        createRoomEnabled: doc ? doc.createRoomEnabled !== false : true,
        updatedAt: doc?.updatedAt ?? null,
        updatedBy: doc?.updatedBy ?? null,
      },
    });
  } catch (err: any) {
    res.status(500).json({ success: false, message: err.message });
  }
}

export async function updateFeatureFlags(req: AdminAuthRequest, res: Response): Promise<void> {
  try {
    const body = req.body || {};
    const updateFields: Record<string, any> = {
      updatedAt: new Date(),
      updatedBy: req.adminUser?.username || 'SYSTEM',
    };
    if (typeof body.tournamentsEnabled === 'boolean') {
      updateFields.tournamentsEnabled = body.tournamentsEnabled;
    }
    if (typeof body.createRoomEnabled === 'boolean') {
      updateFields.createRoomEnabled = body.createRoomEnabled;
    }

    const updated = await PlatformFeatureFlags.findOneAndUpdate(
      { _id: 'global' },
      {
        $set: updateFields,
        $setOnInsert: { _id: 'global' },
      },
      { upsert: true, new: true }
    ).lean();

    await AuditLog.create({
      adminId: String(req.adminUser?.id || req.adminUser?.username || 'SYSTEM'),
      adminUsername: req.adminUser?.username || 'SYSTEM',
      action: 'UPDATE_FEATURE_FLAGS',
      resource: 'platform_feature_flags:global',
      details: updateFields,
      ipAddress: req.ip,
    });

    res.json({
      success: true,
      message: 'Platform feature flags updated',
      features: {
        tournamentsEnabled: updated ? updated.tournamentsEnabled !== false : true,
        createRoomEnabled: updated ? updated.createRoomEnabled !== false : true,
        updatedAt: updated?.updatedAt ?? null,
        updatedBy: updated?.updatedBy ?? null,
      },
    });
  } catch (err: any) {
    res.status(500).json({ success: false, message: err.message });
  }
}
