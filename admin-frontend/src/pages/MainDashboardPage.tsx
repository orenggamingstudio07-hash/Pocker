import React, { useState, useEffect } from 'react';
import { api } from '../api/client';
import {
  TrendingUp,
  DollarSign,
  Gamepad2,
  Percent,
  RefreshCw,
  Users,
  Bot,
} from 'lucide-react';
import { Link } from 'react-router-dom';

export const MainDashboardPage: React.FC = () => {
  const [data, setData] = useState<any>(null);
  const [loading, setLoading] = useState(true);

  const fetchOverview = async () => {
    try {
      const res = await api.get('/overview/metrics');
      if (res.data?.success) {
        setData(res.data);
      }
    } catch (err) {
      console.error(err);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchOverview();
    const interval = setInterval(fetchOverview, 6000);
    return () => clearInterval(interval);
  }, []);

  if (loading && !data) {
    return <div style={{ color: 'var(--text-muted)', padding: '20px' }}>Loading real-time executive metrics...</div>;
  }

  const kpis = data?.kpis || {};
  const hasBackendToday = kpis.totalGamesToday !== undefined;

  const variants = hasBackendToday
    ? (data?.variantDistribution || {})
    : {
        TEXAS_HOLDEM: 0,
        OMAHA: 0,
        PINEAPPLE: 0,
        FIVE_CARD_DRAW: 0,
        RAZZ: 0,
      };

  const rawVariantsAllTime = data?.variantAllTime;
  const variantsAllTime = rawVariantsAllTime || {
    TEXAS_HOLDEM: 0,
    OMAHA: 0,
    PINEAPPLE: 0,
    FIVE_CARD_DRAW: 0,
    RAZZ: 0,
  };

  const rawVariantWagersToday = data?.variantWagersToday;
  const variantWagers = rawVariantWagersToday || {
    TEXAS_HOLDEM: 0,
    OMAHA: 0,
    PINEAPPLE: 0,
    FIVE_CARD_DRAW: 0,
    RAZZ: 0,
  };

  const totalVariantWagers =
    (variantWagers.TEXAS_HOLDEM || 0) +
    (variantWagers.OMAHA || 0) +
    (variantWagers.PINEAPPLE || 0) +
    (variantWagers.FIVE_CARD_DRAW || 0) +
    (variantWagers.RAZZ || 0);

  const totalGamesToday = hasBackendToday ? (kpis.totalGamesToday ?? 0) : 0;
  const displayTotalWagersToday = hasBackendToday
    ? (kpis.totalWagersToday ?? totalVariantWagers)
    : totalVariantWagers;
  const displayGGR = hasBackendToday
    ? (kpis.grossGamingRevenue ?? displayTotalWagersToday)
    : displayTotalWagersToday;

  const totalProfit = kpis.totalProfit ?? 0;
  const realVsRealProfit = kpis.realVsRealProfit ?? 0;
  const realVsBotProfit = kpis.realVsBotProfit ?? 0;

  return (
    <div>
      {/* Header */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: '18px' }}>
        <div>
          <h1 style={{ fontSize: '18px', fontWeight: 700, color: '#fff', letterSpacing: '-0.3px' }}>
            Executive Operations Overview
          </h1>
          <p style={{ fontSize: '12px', color: 'var(--text-muted)' }}>
            Real-time global liquidity, profit analytics, P2P rake & cluster status
          </p>
        </div>

        <button onClick={fetchOverview} className="btn" style={{ fontSize: '11.5px', padding: '5px 10px' }}>
          <RefreshCw size={13} />
          <span>Refresh</span>
        </button>
      </div>

      {/* 1. EXECUTIVE PROFIT & LOSS OVERVIEW (3 Profit Cards) */}
      <div style={{ marginBottom: '10px' }}>
        <h2 style={{ fontSize: '13px', fontWeight: 600, color: 'var(--text-muted)', textTransform: 'uppercase', letterSpacing: '0.4px' }}>
          Executive Profit & Loss Overview
        </h2>
      </div>

      <div className="grid-kpis" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', marginBottom: '22px' }}>
        {/* Card 1: Total Platform Profit */}
        <div className="kpi-card" style={{ borderTop: `3px solid ${totalProfit >= 0 ? 'var(--accent-gold)' : 'var(--accent-rose)'}` }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Total Platform Profit</span>
            <DollarSign size={16} color="var(--accent-gold)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: totalProfit >= 0 ? 'var(--accent-gold)' : 'var(--accent-rose)' }}>
            {totalProfit >= 0 ? '+' : ''}₹{totalProfit.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <span>Real vs Real + Real vs Bot Net</span>
            <strong className="font-mono" style={{ color: '#fff' }}>{kpis.totalGamesAllTime} Matches</strong>
          </div>
        </div>

        {/* Card 2: Real vs Real Profit */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-emerald)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Real vs Real Profit (P2P Rake)</span>
            <Users size={16} color="var(--accent-emerald)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: 'var(--accent-emerald)' }}>
            +₹{realVsRealProfit.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <span>Pure P2P Commission (15%)</span>
            <span className="badge badge-emerald" style={{ fontSize: '10px' }}>{kpis.realVsRealMatchesCount ?? 0} Matches</span>
          </div>
        </div>

        {/* Card 3: Real vs Bot Profit */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-cyan)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Real vs Bot Profit (Bot Net)</span>
            <Bot size={16} color="var(--accent-cyan)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: realVsBotProfit >= 0 ? 'var(--accent-cyan)' : 'var(--accent-rose)' }}>
            {realVsBotProfit >= 0 ? '+' : ''}₹{realVsBotProfit.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <span>Bot Wins minus Bot Losses</span>
            <span className="badge badge-cyan" style={{ fontSize: '10px' }}>{kpis.realVsBotMatchesCount ?? 0} Matches</span>
          </div>
        </div>
      </div>

      {/* 2. MATCH VOLUME & TRAFFIC OVERVIEW (New Line: Total, RvR, RvB Matches) */}
      <div style={{ marginBottom: '10px' }}>
        <h2 style={{ fontSize: '13px', fontWeight: 600, color: 'var(--text-muted)', textTransform: 'uppercase', letterSpacing: '0.4px' }}>
          Matches Volume Overview
        </h2>
      </div>

      <div className="grid-kpis" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', marginBottom: '22px' }}>
        {/* Card 1: Total Matches Played */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-violet)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Total Matches Played</span>
            <Gamepad2 size={16} color="var(--accent-violet)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: 'var(--accent-violet)' }}>
            {kpis.totalGamesAllTime ?? 0}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <span>All-Time Across Variants</span>
            <span className="badge badge-emerald" style={{ fontSize: '10px' }}>Today: {totalGamesToday}</span>
          </div>
        </div>

        {/* Card 2: Real vs Real Total Matches */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-emerald)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Real vs Real Total Matches</span>
            <Users size={16} color="var(--accent-emerald)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: 'var(--accent-emerald)' }}>
            {kpis.realVsRealMatchesCount ?? 0}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <span>Pure Human vs Human</span>
            <span className="badge badge-emerald" style={{ fontSize: '10px' }}>
              {Math.round(((kpis.realVsRealMatchesCount || 0) / (kpis.totalGamesAllTime || 1)) * 100)}% of total
            </span>
          </div>
        </div>

        {/* Card 3: Real vs Bot Total Matches */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-cyan)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Real vs Bot Total Matches</span>
            <Bot size={16} color="var(--accent-cyan)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: 'var(--accent-cyan)' }}>
            {kpis.realVsBotMatchesCount ?? 0}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <span>Human vs Bot AI</span>
            <span className="badge badge-cyan" style={{ fontSize: '10px' }}>
              {Math.round(((kpis.realVsBotMatchesCount || 0) / (kpis.totalGamesAllTime || 1)) * 100)}% of total
            </span>
          </div>
        </div>
      </div>

      {/* 3. VARIANT TOTAL MATCHES (4 Separate Cards for Each Variant) */}
      <div style={{ marginBottom: '10px' }}>
        <h2 style={{ fontSize: '13px', fontWeight: 600, color: 'var(--text-muted)', textTransform: 'uppercase', letterSpacing: '0.4px' }}>
          Variant Total Matches
        </h2>
      </div>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: '12px', marginBottom: '22px' }}>
        {/* Variant 1: Texas Hold'em */}
        <Link to="/variants/holdem" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-emerald)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>Texas Hold'em</span>
              <span className="badge badge-emerald">TEXAS_HOLDEM</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              {variantsAllTime.TEXAS_HOLDEM ?? 0}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Hands (Total)</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-emerald)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today: <strong>{variants.TEXAS_HOLDEM ?? 0}</strong> Hands</span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 2: No-Limit Omaha */}
        <Link to="/variants/omaha" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-cyan)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>No-Limit Omaha</span>
              <span className="badge badge-cyan">OMAHA</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              {variantsAllTime.OMAHA ?? 0}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Hands (Total)</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-cyan)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today: <strong>{variants.OMAHA ?? 0}</strong> Hands</span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 3: Pineapple Poker */}
        <Link to="/variants/pineapple" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-amber)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>Pineapple Poker</span>
              <span className="badge badge-amber">PINEAPPLE</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              {variantsAllTime.PINEAPPLE ?? 0}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Hands (Total)</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-amber)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today: <strong>{variants.PINEAPPLE ?? 0}</strong> Hands</span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 4: 5-Card Draw */}
        <Link to="/variants/draw-razz" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-violet)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>5-Card Draw</span>
              <span className="badge badge-violet">FIVE_CARD_DRAW</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              {variantsAllTime.FIVE_CARD_DRAW ?? 0}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Hands (Total)</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-violet)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today: <strong>{variants.FIVE_CARD_DRAW ?? 0}</strong> Hands</span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 5: 7-Card Stud Razz */}
        <Link to="/variants/draw-razz" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-rose)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>7-Card Stud Razz</span>
              <span className="badge badge-rose">RAZZ</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              {variantsAllTime.RAZZ ?? 0}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Hands (Total)</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-rose)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today: <strong>{variants.RAZZ ?? 0}</strong> Hands</span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>
      </div>

      {/* 4. TODAY'S OPERATIONAL LIQUIDITY & FINANCIALS */}
      <div style={{ marginBottom: '10px' }}>
        <h2 style={{ fontSize: '13px', fontWeight: 600, color: 'var(--text-muted)', textTransform: 'uppercase', letterSpacing: '0.4px' }}>
          Today's Operational Liquidity & Financials
        </h2>
      </div>
      <div className="grid-kpis" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', marginBottom: '16px' }}>
        {/* Card 1: Today's Total Matches */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-emerald)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Today's Total Matches</span>
            <Gamepad2 size={16} color="var(--accent-emerald)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: 'var(--accent-emerald)' }}>
            {totalGamesToday}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: '4px' }}>
              <TrendingUp size={12} color="var(--accent-emerald)" />
              <span>Across All Variants</span>
            </div>
            <span className="badge badge-emerald" style={{ fontSize: '10px' }}>
              All-Time: {kpis.totalGamesAllTime ?? 0}
            </span>
          </div>
        </div>

        {/* Card 2: Today's Total Wagers */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-cyan)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Today's Total Wagers</span>
            <DollarSign size={16} color="var(--accent-cyan)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: 'var(--accent-cyan)' }}>
            ₹{displayTotalWagersToday.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--accent-emerald)', justifyContent: 'space-between' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: '4px' }}>
              <TrendingUp size={12} />
              <span>Active Match Entries</span>
            </div>
            <span className="badge badge-cyan" style={{ fontSize: '10px' }}>{totalGamesToday} Matches Today</span>
          </div>
        </div>

        {/* Card 3: Today's Gross Gaming Revenue */}
        <div className="kpi-card" style={{ borderTop: '3px solid var(--accent-gold)' }}>
          <div className="kpi-card-header">
            <span className="kpi-card-title">Today's Gross Gaming Revenue</span>
            <TrendingUp size={16} color="var(--accent-gold)" />
          </div>
          <div className="kpi-card-value font-mono" style={{ color: 'var(--accent-gold)' }}>
            ₹{displayGGR.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
          </div>
          <div className="kpi-card-delta" style={{ color: 'var(--text-muted)', justifyContent: 'space-between' }}>
            <span>Payouts: ₹{(kpis.totalPayoutsToday ?? 0).toLocaleString('en-IN')}</span>
            <span className="badge badge-gold" style={{ fontSize: '10px' }}>100% Retained</span>
          </div>
        </div>
      </div>

      {/* Today's Variant Total Wagers (4 Cards) */}
      <div style={{ marginBottom: '10px' }}>
        <h3 style={{ fontSize: '12px', fontWeight: 600, color: 'var(--text-muted)', textTransform: 'uppercase', letterSpacing: '0.4px' }}>
          Today's Variant Total Wagers
        </h3>
      </div>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: '12px', marginBottom: '22px' }}>
        {/* Variant 1: Texas Hold'em Wagers */}
        <Link to="/variants/holdem" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-emerald)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>Texas Hold'em</span>
              <span className="badge badge-emerald">TEXAS_HOLDEM</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              ₹{(variantWagers.TEXAS_HOLDEM ?? 0).toLocaleString('en-IN')} <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Today's Buy-ins</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-emerald)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today Hands: <strong>{variants.TEXAS_HOLDEM ?? 0}</strong></span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 2: No-Limit Omaha Wagers */}
        <Link to="/variants/omaha" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-cyan)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>No-Limit Omaha</span>
              <span className="badge badge-cyan">OMAHA</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              ₹{(variantWagers.OMAHA ?? 0).toLocaleString('en-IN')} <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Today's Buy-ins</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-cyan)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today Hands: <strong>{variants.OMAHA ?? 0}</strong></span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 3: Pineapple Poker Wagers */}
        <Link to="/variants/pineapple" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-amber)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>Pineapple Poker</span>
              <span className="badge badge-amber">PINEAPPLE</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              ₹{(variantWagers.PINEAPPLE ?? 0).toLocaleString('en-IN')}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Today's Buy-ins</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-amber)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today Hands: <strong>{variants.PINEAPPLE ?? 0}</strong></span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 4: 5-Card Draw Wagers */}
        <Link to="/variants/draw-razz" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-violet)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>5-Card Draw</span>
              <span className="badge badge-violet">FIVE_CARD_DRAW</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              ₹{(variantWagers.FIVE_CARD_DRAW ?? 0).toLocaleString('en-IN')}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Today's Buy-ins</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-violet)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today Hands: <strong>{variants.FIVE_CARD_DRAW ?? 0}</strong></span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>

        {/* Variant 5: 7-Card Stud Razz Wagers */}
        <Link to="/variants/draw-razz" style={{ textDecoration: 'none' }}>
          <div className="kpi-card" style={{ borderLeft: '3px solid var(--accent-rose)', cursor: 'pointer' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span style={{ fontSize: '13px', fontWeight: 600, color: '#fff' }}>7-Card Stud Razz</span>
              <span className="badge badge-rose">RAZZ</span>
            </div>
            <div style={{ fontSize: '22px', fontWeight: 700, marginTop: '8px', color: '#fff' }} className="font-mono">
              ₹{(variantWagers.RAZZ ?? 0).toLocaleString('en-IN')}{' '}
              <span style={{ fontSize: '12px', color: 'var(--text-dim)', fontWeight: 400 }}>Today's Buy-ins</span>
            </div>
            <div style={{ fontSize: '11px', color: 'var(--accent-rose)', marginTop: '6px', display: 'flex', justifyContent: 'space-between' }}>
              <span>Today Hands: <strong>{variants.RAZZ ?? 0}</strong></span>
              <span>Dashboard →</span>
            </div>
          </div>
        </Link>
      </div>
    </div>
  );
};

