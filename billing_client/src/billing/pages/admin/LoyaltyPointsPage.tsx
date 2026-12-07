import React, { useEffect, useState } from 'react';
import { toast } from 'react-toastify';
import { adminApi, adminData, adminError } from '../../../api/admin/admin-api-service';
import '../master/Master.css';

type Row = { id: number; name: string; phone: string; points: number };

const LoyaltyPointsPage: React.FC = () => {
  const [term, setTerm] = useState('');
  const [rows, setRows] = useState<Row[]>([]);
  const [busy, setBusy] = useState(false);

  const load = async (search = term) => {
    setBusy(true);
    try {
      setRows(adminData<Row[]>(await adminApi.loyaltyCustomers(search.trim() || undefined)) || []);
    } catch (err) {
      toast.error(adminError(err, 'Could not load loyalty customers'));
    } finally {
      setBusy(false);
    }
  };

  useEffect(() => {
    load('');
  }, []);

  const total = rows.reduce((s, r) => s + Number(r.points || 0), 0);

  return (
    <div className="mst-page">
      <h2 className="mst-title">
        <i className="fas fa-gift" /> Loyalty Points
      </h2>
      <div className="mst-card" style={{ marginBottom: 12 }}>
        <div className="mst-card-b mst-form">
          <div className="mst-fg">
            <label>Search customer</label>
            <input
              className="mst-inp"
              value={term}
              placeholder="Name or phone"
              onChange={(e) => setTerm(e.target.value)}
              onKeyDown={(e) => e.key === 'Enter' && load()}
            />
          </div>
          <div className="mst-actions">
            <button className="mst-btn mst-btn-primary" type="button" disabled={busy} onClick={() => load()}>
              {busy ? 'Loading…' : 'Search'}
            </button>
            <button
              className="mst-btn mst-btn-outline"
              type="button"
              onClick={() => {
                setTerm('');
                load('');
              }}
            >
              All
            </button>
          </div>
        </div>
      </div>
      <div className="mst-card">
        <div className="mst-card-h">
          <span>Customers with loyalty points</span>
          <span>Total: ₹{total.toFixed(2)}</span>
        </div>
        <div className="mst-table-wrap">
          <table className="mst-table">
            <thead>
              <tr>
                <th>#</th>
                <th>Customer</th>
                <th>Phone</th>
                <th className="num">Loyalty Points (₹)</th>
              </tr>
            </thead>
            <tbody>
              {rows.length === 0 && (
                <tr>
                  <td colSpan={4} className="mst-empty">No customers with loyalty points</td>
                </tr>
              )}
              {rows.map((row, i) => (
                <tr key={row.id}>
                  <td>{i + 1}</td>
                  <td>{row.name}</td>
                  <td>{row.phone}</td>
                  <td className="num">{Number(row.points || 0).toFixed(2)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};

export default LoyaltyPointsPage;
