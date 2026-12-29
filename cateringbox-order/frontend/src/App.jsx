import { useEffect, useState } from "react";
import {
  changeOrderQuantity,
  confirmOrder,
  createOrder,
  deliverOrder,
  fetchDailyReport,
  fetchHealth,
  fetchMenuItems,
  fetchOrderDetail,
  fetchOrders,
} from "./api/ordersApi";

const INITIAL_FORM = {
  menuItemId: "1",
  companyName: "",
  deliveryDate: "2026-12-18",
  quantity: "10",
};

const STATUS_LABELS = {
  PENDING: "Chờ xác nhận",
  CONFIRMED: "Đã xác nhận",
  DELIVERED: "Đã giao",
  CANCELLED: "Đã huỷ",
};

const money = (value) => `${Number(value || 0).toLocaleString("vi-VN")} VND`;

export default function App() {
  const [today, setToday] = useState("...");
  const [menuItems, setMenuItems] = useState([]);
  const [orders, setOrders] = useState([]);
  const [form, setForm] = useState(INITIAL_FORM);
  const [filters, setFilters] = useState({ status: "", date: "" });
  const [banner, setBanner] = useState(null);
  const [increaseTarget, setIncreaseTarget] = useState(null);
  const [newQuantityInput, setNewQuantityInput] = useState("");
  const [deliverTarget, setDeliverTarget] = useState(null);
  const [lateMinutesInput, setLateMinutesInput] = useState("0");
  const [historyPanel, setHistoryPanel] = useState(null);
  const [reportDate, setReportDate] = useState("2026-12-15");
  const [report, setReport] = useState(null);

  async function loadReport(targetDate = reportDate) {
    try {
      const data = await fetchDailyReport(targetDate);
      setReport(data);
    } catch (err) {
      setBanner({ type: "err", text: err.message });
    }
  }

  async function refreshList(nextFilters = filters) {
    try {
      const [healthData, ordersData] = await Promise.all([fetchHealth(), fetchOrders(nextFilters)]);
      setToday(healthData.today);
      setOrders(ordersData.orders);
    } catch (err) {
      setBanner({ type: "err", text: err.message });
    }
  }

  useEffect(() => {
    refreshList();
    fetchMenuItems()
      .then((data) => setMenuItems(data.menuItems))
      .catch((err) => setBanner({ type: "err", text: err.message }));
    loadReport("2026-12-15");
  }, []);

  async function handleCreate(event) {
    event.preventDefault();
    try {
      const data = await createOrder({ ...form, menuItemId: Number(form.menuItemId), quantity: Number(form.quantity) });
      setBanner({ type: "ok", text: `Đã tạo đơn #${data.order.id}` });
      setForm(INITIAL_FORM);
      await refreshList();
    } catch (err) {
      setBanner({ type: "err", text: err.message });
    }
  }

  async function handleConfirm(orderId) {
    try {
      await confirmOrder(orderId);
      setBanner({ type: "ok", text: `Đã xác nhận đơn #${orderId}` });
      await refreshList();
    } catch (err) {
      setBanner({ type: "err", text: err.message });
    }
  }

  function openIncrease(order) {
    setDeliverTarget(null);
    setIncreaseTarget(order);
    setNewQuantityInput(String(order.quantity + 5));
  }

  async function handleIncreaseSubmit(event) {
    event.preventDefault();
    if (!increaseTarget) return;
    try {
      const parsed = Number(newQuantityInput);
      const data = await changeOrderQuantity(increaseTarget.id, parsed);
      setBanner({
        type: "ok",
        text: `Đã tăng suất đơn #${increaseTarget.id} lên ${data.order.quantity} suất (phí lần này: ${money(data.fee)})`,
      });
      setIncreaseTarget(null);
      setHistoryPanel({ order: data.order, history: data.history });
      await refreshList();
    } catch (err) {
      setBanner({ type: "err", text: err.message });
    }
  }

  function openDeliver(order) {
    setIncreaseTarget(null);
    setDeliverTarget(order);
    setLateMinutesInput("0");
  }

  async function handleDeliverSubmit(event) {
    event.preventDefault();
    if (!deliverTarget) return;
    try {
      const data = await deliverOrder(deliverTarget.id, lateMinutesInput);
      setBanner({
        type: "ok",
        text: `Đã giao đơn #${deliverTarget.id} · Tổng tiền: ${money(data.order.totalAmount)}`,
      });
      setDeliverTarget(null);
      await refreshList();
      if (reportDate === data.order.deliveryDate) {
        await loadReport(reportDate);
      }
    } catch (err) {
      setBanner({ type: "err", text: err.message });
    }
  }

  async function handleViewHistory(orderId) {
    try {
      const data = await fetchOrderDetail(orderId);
      setHistoryPanel(data);
    } catch (err) {
      setBanner({ type: "err", text: err.message });
    }
  }

  function changeFilter(field, value) {
    const next = { ...filters, [field]: value };
    setFilters(next);
    refreshList(next);
  }

  function clearFilters() {
    const next = { status: "", date: "" };
    setFilters(next);
    refreshList(next);
  }

  return (
    <div>
      <h1>CateringBox</h1>
      <div className="meta">Đặt suất ăn cho công ty · Ngày hệ thống: {today}</div>

      {banner && <div className={`banner ${banner.type}`}>{banner.text}</div>}

      <div className="card">
        <h3>Tạo đơn suất ăn</h3>
        <form className="form-grid" onSubmit={handleCreate}>
          <select value={form.menuItemId} onChange={(e) => setForm({ ...form, menuItemId: e.target.value })}>
            {menuItems.map((item) => (
              <option key={item.id} value={item.id}>
                {item.name} ({money(item.unitPrice)}/suất, {item.dailyLimit} suất/ngày)
              </option>
            ))}
          </select>
          <input
            placeholder="Tên công ty"
            value={form.companyName}
            onChange={(e) => setForm({ ...form, companyName: e.target.value })}
          />
          <span />
          <label>
            Ngày giao <input type="date" value={form.deliveryDate} onChange={(e) => setForm({ ...form, deliveryDate: e.target.value })} />
          </label>
          <label>
            Số suất <input type="number" min="5" value={form.quantity} onChange={(e) => setForm({ ...form, quantity: e.target.value })} />
          </label>
          <button type="submit">Tạo đơn</button>
        </form>
      </div>

      <div className="card">
        <h3>Báo cáo theo ngày giao</h3>
        <form
          className="inline-form"
          onSubmit={(e) => {
            e.preventDefault();
            loadReport(reportDate);
          }}
        >
          <label>
            Ngày giao{" "}
            <input
              type="date"
              aria-label="Ngày báo cáo"
              value={reportDate}
              onChange={(e) => {
                setReportDate(e.target.value);
                if (e.target.value) loadReport(e.target.value);
              }}
            />
          </label>
          <button type="submit">Xem báo cáo</button>
        </form>
        {report && (
          <div className="report-grid">
            <div className="report-box">
              <div className="meta">Số đơn đã giao</div>
              <strong>{report.deliveredOrdersCount}</strong>
            </div>
            <div className="report-box">
              <div className="meta">Tổng suất đã giao</div>
              <strong>{report.deliveredQuantity} / {report.totalDailyLimit}</strong>
            </div>
            <div className="report-box">
              <div className="meta">Tỷ lệ lấp đầy</div>
              <strong>{report.fillRatePercent}%</strong>
            </div>
            <div className="report-box">
              <div className="meta">Doanh thu</div>
              <strong>{money(report.totalRevenue)}</strong>
            </div>
          </div>
        )}
      </div>

      {increaseTarget && (
        <div className="card">
          <h3>Tăng suất đơn #{increaseTarget.id} ({increaseTarget.companyName})</h3>
          <p className="meta">
            Món: {increaseTarget.menuItem?.name} · Hiện tại: {increaseTarget.quantity} suất · Đã tăng: {increaseTarget.modifyCount}/2 lần · Ngày giao: {increaseTarget.deliveryDate}
          </p>
          <form className="inline-form" onSubmit={handleIncreaseSubmit}>
            <label>
              Số suất mới{" "}
              <input
                type="number"
                min={increaseTarget.quantity + 1}
                value={newQuantityInput}
                onChange={(e) => setNewQuantityInput(e.target.value)}
              />
            </label>
            <button type="submit">Lưu tăng suất</button>
            <button type="button" className="secondary" onClick={() => setIncreaseTarget(null)}>Huỷ</button>
          </form>
        </div>
      )}

      {deliverTarget && (
        <div className="card">
          <h3>Giao đơn #{deliverTarget.id} ({deliverTarget.companyName})</h3>
          <p className="meta">
            Món: {deliverTarget.menuItem?.name} · Số suất: {deliverTarget.quantity} · Tạm tính: {money(deliverTarget.baseAmount + deliverTarget.addedAmount)} · Ngày giao: {deliverTarget.deliveryDate}
          </p>
          <form className="inline-form" onSubmit={handleDeliverSubmit}>
            <label>
              Số phút trễ{" "}
              <input
                type="number"
                min="0"
                value={lateMinutesInput}
                onChange={(e) => setLateMinutesInput(e.target.value)}
              />
            </label>
            <button type="submit">Xác nhận giao đơn</button>
            <button type="button" className="secondary" onClick={() => setDeliverTarget(null)}>Huỷ</button>
          </form>
        </div>
      )}

      {historyPanel && (
        <div className="card">
          <div className="panel-header">
            <h3>Lịch sử tăng suất — Đơn #{historyPanel.order.id} ({historyPanel.order.companyName})</h3>
            <button type="button" className="secondary" onClick={() => setHistoryPanel(null)}>Đóng</button>
          </div>
          {historyPanel.history.length === 0 ? (
            <p className="meta">Chưa có bản ghi tăng suất nào trong lịch sử.</p>
          ) : (
            <table>
              <thead>
                <tr>
                  <th>Lần</th><th>Số cũ</th><th>Số mới</th><th>Số thêm</th><th>Phí</th><th>Ngày thực hiện</th>
                </tr>
              </thead>
              <tbody>
                {historyPanel.history.map((log, idx) => (
                  <tr key={log.id}>
                    <td>{idx + 1}</td>
                    <td>{log.oldQuantity}</td>
                    <td>{log.newQuantity}</td>
                    <td>+{log.addedBoxes}</td>
                    <td>{money(log.fee)}</td>
                    <td>{log.changedDate}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      )}

      <div className="card">
        <div className="filter-row">
          <select value={filters.status} onChange={(e) => changeFilter("status", e.target.value)}>
            <option value="">Tất cả trạng thái</option>
            {Object.entries(STATUS_LABELS).map(([value, label]) => (
              <option key={value} value={value}>{label}</option>
            ))}
          </select>
          <input
            type="date"
            aria-label="Lọc ngày giao"
            value={filters.date}
            onChange={(e) => changeFilter("date", e.target.value)}
          />
          {(filters.status || filters.date) && (
            <button type="button" className="secondary" onClick={clearFilters}>Xoá lọc</button>
          )}
        </div>
        <table>
          <thead>
            <tr>
              <th>ID</th><th>Món</th><th>Công ty</th><th>Ngày giao</th><th>Số suất</th><th>Tạm tính</th><th>Phí DV</th><th>VAT</th><th>Tổng tiền</th><th>Trạng thái</th><th>Thao tác</th>
            </tr>
          </thead>
          <tbody>
            {orders.map((order) => (
              <tr key={order.id}>
                <td>{order.id}</td>
                <td>{order.menuItem?.name}</td>
                <td>{order.companyName}</td>
                <td>{order.deliveryDate}</td>
                <td>{order.quantity} (tăng {order.modifyCount}/2)</td>
                <td>{money(order.baseAmount + order.addedAmount)}</td>
                <td>{order.status === "DELIVERED" ? money(order.serviceFee) : "-"}</td>
                <td>{order.status === "DELIVERED" ? money(order.vatAmount) : "-"}</td>
                <td>{order.status === "DELIVERED" ? money(order.totalAmount) : "-"}</td>
                <td>
                  {STATUS_LABELS[order.status] || order.status}
                  {order.status === "DELIVERED" && order.deliveredDate && (
                    <div className="meta">
                      {order.deliveredDate}{order.lateMinutes > 0 ? ` (trễ ${order.lateMinutes}p)` : ""}
                    </div>
                  )}
                </td>
                <td className="actions-cell">
                  {order.status === "PENDING" && (
                    <button type="button" onClick={() => handleConfirm(order.id)}>Xác nhận</button>
                  )}
                  {(order.status === "PENDING" || order.status === "CONFIRMED") && (
                    <button type="button" onClick={() => openIncrease(order)}>Tăng suất</button>
                  )}
                  {order.status === "CONFIRMED" && (
                    <button type="button" onClick={() => openDeliver(order)}>Giao đơn</button>
                  )}
                  <button type="button" className="secondary" onClick={() => handleViewHistory(order.id)}>
                    Lịch sử
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
