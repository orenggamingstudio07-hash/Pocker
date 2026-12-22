import React, { useState, useEffect } from 'react';
import { api } from '../api/client';
import { Sliders, CheckCircle, RefreshCw, Save } from 'lucide-react';

export const RulesConfigPage: React.FC = () => {
  const [configs, setConfigs] = useState<Record<string, any>>({});
  const [features, setFeatures] = useState<{ tournamentsEnabled: boolean; createRoomEnabled: boolean }>({
    tournamentsEnabled: true,
    createRoomEnabled: true,
  });
  const [loading, setLoading] = useState(true);
  const [saveStatus, setSaveStatus] = useState<string | null>(null);

  const fetchConfigs = async () => {
    try {
      const [rulesRes, featuresRes] = await Promise.all([
        api.get('/config/rulesets'),
        api.get('/config/features').catch(() => null),
      ]);
      if (rulesRes.data?.success) {
        setConfigs(rulesRes.data.configs || {});
      }
      if (featuresRes?.data?.success && featuresRes.data.features) {
        setFeatures({
          tournamentsEnabled: featuresRes.data.features.tournamentsEnabled !== false,
          createRoomEnabled: featuresRes.data.features.createRoomEnabled !== false,
        });
      }
    } catch (err) {
      console.error(err);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchConfigs();
  }, []);

  const handleToggleFeature = async (field: 'tournamentsEnabled' | 'createRoomEnabled') => {
    const nextValue = !features[field];
    try {
      setSaveStatus(`Updating ${field === 'tournamentsEnabled' ? 'Tournaments' : 'Create Room'}...`);
      const res = await api.put('/config/features', { [field]: nextValue });
      if (res.data?.features) {
        setFeatures({
          tournamentsEnabled: res.data.features.tournamentsEnabled !== false,
          createRoomEnabled: res.data.features.createRoomEnabled !== false,
        });
      } else {
        setFeatures((prev) => ({ ...prev, [field]: nextValue }));
      }
      setSaveStatus(
        `${field === 'tournamentsEnabled' ? 'Tournaments' : 'Create Room'} ${nextValue ? 'enabled' : 'disabled'}!`
      );
      setTimeout(() => setSaveStatus(null), 3000);
    } catch (err: any) {
      alert(`Save failed: ${err.response?.data?.message || err.message}`);
      setSaveStatus(null);
    }
  };

  const handleUpdate = async (variantKey: string, field: string, value: any) => {
    try {
      setSaveStatus(`Updating ${variantKey}...`);
      await api.put(`/config/rulesets/${variantKey}`, { [field]: Number(value) });
      setConfigs((prev) => ({
        ...prev,
        [variantKey]: { ...prev[variantKey], [field]: Number(value) },
      }));
      setSaveStatus(`Saved ${variantKey} successfully!`);
      setTimeout(() => setSaveStatus(null), 3000);
    } catch (err: any) {
      alert(`Save failed: ${err.message}`);
      setSaveStatus(null);
    }
  };

  return (
    <div>
      {/* Header */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: '18px' }}>
        <div>
          <div style={{ display: 'flex', alignItems: 'center', gap: '8px' }}>
            <Sliders size={18} color="var(--accent-gold)" />
            <h1 style={{ fontSize: '18px', fontWeight: 700, color: '#fff' }}>
              Platform Features, Poker Rules & Rake Config
            </h1>
          </div>
          <p style={{ fontSize: '12px', color: 'var(--text-muted)', marginTop: '2px' }}>
            Enable or disable player features (Tournaments, Create Room) and view/tune variant parameters
          </p>
        </div>

        <button onClick={fetchConfigs} className="btn" style={{ fontSize: '11.5px', padding: '5px 10px' }}>
          <RefreshCw size={13} />
          <span>Reload Configs</span>
        </button>
      </div>

      {saveStatus && (
        <div style={{ background: 'rgba(16, 185, 129, 0.15)', border: '1px solid rgba(16, 185, 129, 0.35)', color: '#34d399', padding: '10px 14px', borderRadius: '6px', marginBottom: '16px', display: 'flex', alignItems: 'center', gap: '8px', fontSize: '12px' }}>
          <CheckCircle size={15} />
          <span>{saveStatus}</span>
        </div>
      )}

      {loading ? (
        <div style={{ color: 'var(--text-muted)', padding: '24px' }}>Loading active ruleset parameters...</div>
      ) : (
        <>
          <div className="table-panel" style={{ padding: '16px', marginBottom: '18px' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '12px', borderBottom: '1px solid var(--border-subtle)', paddingBottom: '8px' }}>
              <span style={{ fontSize: '14px', fontWeight: 600, color: '#fff' }}>Platform Feature Controls</span>
              <span className="badge badge-gold">GLOBAL</span>
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: '12px' }}>
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '10px 12px', background: 'var(--bg-input)', borderRadius: '8px', border: '1px solid var(--border-subtle)' }}>
                <div>
                  <div style={{ color: '#fff', fontWeight: 600, fontSize: '13px' }}>Tournaments</div>
                  <div style={{ color: 'var(--text-muted)', fontSize: '11.5px' }}>Player tournament lobby & registration</div>
                </div>
                <button
                  type="button"
                  onClick={() => void handleToggleFeature('tournamentsEnabled')}
                  className={features.tournamentsEnabled ? 'btn btn-primary' : 'btn'}
                  style={{ minWidth: '92px', fontSize: '12px' }}
                >
                  {features.tournamentsEnabled ? 'Enabled' : 'Disabled'}
                </button>
              </div>
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '10px 12px', background: 'var(--bg-input)', borderRadius: '8px', border: '1px solid var(--border-subtle)' }}>
                <div>
                  <div style={{ color: '#fff', fontWeight: 600, fontSize: '13px' }}>Create Room</div>
                  <div style={{ color: 'var(--text-muted)', fontSize: '11.5px' }}>Private room creation & room code join</div>
                </div>
                <button
                  type="button"
                  onClick={() => void handleToggleFeature('createRoomEnabled')}
                  className={features.createRoomEnabled ? 'btn btn-primary' : 'btn'}
                  style={{ minWidth: '92px', fontSize: '12px' }}
                >
                  {features.createRoomEnabled ? 'Enabled' : 'Disabled'}
                </button>
              </div>
            </div>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(340px, 1fr))', gap: '16px' }}>
          {Object.entries(configs).map(([variantKey, cfg]) => (
            <div key={variantKey} className="table-panel" style={{ padding: '16px' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '12px', borderBottom: '1px solid var(--border-subtle)', paddingBottom: '8px' }}>
                <span style={{ fontSize: '14px', fontWeight: 600, color: '#fff' }}>{cfg.variantName || variantKey}</span>
                <span className="badge badge-emerald">{variantKey}</span>
              </div>

              <div style={{ display: 'flex', flexDirection: 'column', gap: '12px', fontSize: '12px' }}>
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '8px' }}>
                  <div>
                    <label style={{ display: 'block', color: 'var(--text-dim)', fontSize: '11px', textTransform: 'uppercase', marginBottom: '4px' }}>
                      Rake Commission (%)
                    </label>
                    <input
                      type="number"
                      step="0.5"
                      defaultValue={cfg.rakePercentage ?? 15.0}
                      onBlur={(e) => handleUpdate(variantKey, 'rakePercentage', e.target.value)}
                      className="font-mono"
                      style={{ background: 'var(--bg-input)', border: '1px solid var(--border-subtle)', borderRadius: '6px', padding: '6px 10px', color: '#fff', fontSize: '13px', width: '100%' }}
                    />
                  </div>
                  <div>
                    <label style={{ display: 'block', color: 'var(--text-dim)', fontSize: '11px', textTransform: 'uppercase', marginBottom: '4px' }}>
                      Turn Timeout (s)
                    </label>
                    <input
                      type="number"
                      defaultValue={cfg.turnTimeoutSeconds ?? 20}
                      onBlur={(e) => handleUpdate(variantKey, 'turnTimeoutSeconds', e.target.value)}
                      className="font-mono"
                      style={{ background: 'var(--bg-input)', border: '1px solid var(--border-subtle)', borderRadius: '6px', padding: '6px 10px', color: '#fff', fontSize: '13px', width: '100%' }}
                    />
                  </div>
                </div>

                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '8px' }}>
                  <div>
                    <label style={{ display: 'block', color: 'var(--text-dim)', fontSize: '11px', textTransform: 'uppercase', marginBottom: '4px' }}>
                      Small Blind
                    </label>
                    <input
                      type="number"
                      defaultValue={cfg.smallBlind ?? 10}
                      onBlur={(e) => handleUpdate(variantKey, 'smallBlind', e.target.value)}
                      className="font-mono"
                      style={{ background: 'var(--bg-input)', border: '1px solid var(--border-subtle)', borderRadius: '6px', padding: '6px 10px', color: '#fff', fontSize: '13px', width: '100%' }}
                    />
                  </div>
                  <div>
                    <label style={{ display: 'block', color: 'var(--text-dim)', fontSize: '11px', textTransform: 'uppercase', marginBottom: '4px' }}>
                      Big Blind
                    </label>
                    <input
                      type="number"
                      defaultValue={cfg.bigBlind ?? 20}
                      onBlur={(e) => handleUpdate(variantKey, 'bigBlind', e.target.value)}
                      className="font-mono"
                      style={{ background: 'var(--bg-input)', border: '1px solid var(--border-subtle)', borderRadius: '6px', padding: '6px 10px', color: '#fff', fontSize: '13px', width: '100%' }}
                    />
                  </div>
                </div>

                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '8px' }}>
                  <div>
                    <label style={{ display: 'block', color: 'var(--text-dim)', fontSize: '11px', textTransform: 'uppercase', marginBottom: '4px' }}>
                      Max Players
                    </label>
                    <input
                      type="number"
                      defaultValue={cfg.maxPlayers ?? 6}
                      onBlur={(e) => handleUpdate(variantKey, 'maxPlayers', e.target.value)}
                      className="font-mono"
                      style={{ background: 'var(--bg-input)', border: '1px solid var(--border-subtle)', borderRadius: '6px', padding: '6px 10px', color: '#fff', fontSize: '13px', width: '100%' }}
                    />
                  </div>
                  <div>
                    <label style={{ display: 'block', color: 'var(--text-dim)', fontSize: '11px', textTransform: 'uppercase', marginBottom: '4px' }}>
                      Min Buy-In
                    </label>
                    <input
                      type="number"
                      defaultValue={cfg.minBuyIn ?? 200}
                      onBlur={(e) => handleUpdate(variantKey, 'minBuyIn', e.target.value)}
                      className="font-mono"
                      style={{ background: 'var(--bg-input)', border: '1px solid var(--border-subtle)', borderRadius: '6px', padding: '6px 10px', color: '#fff', fontSize: '13px', width: '100%' }}
                    />
                  </div>
                </div>
              </div>
            </div>
          ))}
          </div>
        </>
      )}
    </div>
  );
};
