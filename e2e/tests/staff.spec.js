import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { api, expand, holdResponse, loginApi, loginUi, mutate, requestCard } from './auth.js';

const staffRow = (page, person) => page.getByRole('form', { name: `Staff ${person.name}`, exact: true });
async function open(page) {
  await page.getByText('Manage support staff', { exact: true }).click();
  await expect(page.getByText(/^\d+ staff shown/)).toBeVisible();
}

test('staff lifecycle keeps assignments, history and reloads consistent', async ({ page, request }) => {
  const prefix = `staff-life-${randomUUID().slice(0, 8)}`;
  await loginApi(request);
  const assigned = await api(request, 'POST', '/api/requests', { title: prefix, description: 'Staff lifecycle' });
  const waiting = await api(request, 'POST', '/api/requests', { title: `${prefix} waiting`, description: 'Pending assignment' });
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(prefix);
  const card = requestCard(page, prefix);
  await expand(card);
  await open(page);
  await page.getByRole('textbox', { name: 'Staff name', exact: true }).fill(prefix);
  const person = await mutate(page, 'POST', '/api/staff', () => page.getByRole('button', { name: 'Create staff', exact: true }).click());
  const select = card.getByRole('combobox', { name: `Assigned staff for ${prefix}` });
  await select.selectOption(person.id);
  await mutate(page, 'PATCH', `/api/requests/${assigned.id}/assignment`, () => card.getByRole('button', { name: 'Save assignment' }).click());
  const renamed = `${prefix} renamed`;
  let row = staffRow(page, person);
  await row.getByRole('textbox').fill(renamed);
  await mutate(page, 'PUT', `/api/staff/${person.id}`, () => row.getByRole('button', { name: 'Save name' }).click());
  person.name = renamed;
  row = staffRow(page, person);
  await expect(card).toContainText(`Assigned staff: ${renamed}`);
  const waitingCard = requestCard(page, waiting.title);
  await expand(waitingCard);
  const pending = waitingCard.getByRole('combobox', { name: `Assigned staff for ${waiting.title}` });
  await pending.selectOption(person.id);
  await mutate(page, 'PATCH', `/api/staff/${person.id}/active`, () => row.getByRole('button', { name: 'Deactivate', exact: true }).click());
  await expect(row).toContainText('Inactive');
  await expect(card).toContainText(`Assigned staff: ${renamed} (inactive)`);
  await card.getByText('Change history', { exact: true }).click();
  await expect(card.getByRole('list', { name: `Change history for ${prefix}` }).getByRole('listitem'))
    .toContainText([`${renamed} was deactivated`, `${prefix} was renamed to ${renamed}`, `Unassigned → ${prefix}`, 'Created']);
  await expect(card.getByRole('list', { name: `Change history for ${prefix}` })).not.toContainText('[');
  await expect(select).toHaveValue(person.id);
  await expect(select.locator('option', { hasText: person.name })).toHaveJSProperty('disabled', true);
  await expect(pending).toHaveValue('');
  await expect(pending.locator('option', { hasText: person.name })).toHaveCount(0);
  expect(await api(request, 'GET', `/api/requests/${assigned.id}`)).toMatchObject({ assigneeId: person.id, assigneeActive: false });
  const history = await api(request, 'GET', `/api/requests/${assigned.id}/history`);
  expect(history.items.find(item => item.field === 'ASSIGNEE').newValue).toContain(prefix);
  expect(history.items.find(item => item.field === 'ASSIGNEE').newValue).not.toContain('renamed');
  await mutate(page, 'PATCH', `/api/staff/${person.id}/active`, () => row.getByRole('button', { name: 'Reactivate' }).click());
  await expect(select.locator('option', { hasText: person.name })).toHaveJSProperty('disabled', false);
  await page.reload();
  await open(page);
  await page.getByRole('searchbox', { name: 'Search staff' }).fill(renamed);
  await expect(staffRow(page, person)).toContainText('Active');
  await page.locator('#staff-management-root').screenshot({ path: '/results/staff.png' });
  expect(await api(request, 'GET', `/api/requests/${assigned.id}`)).toMatchObject({ assignee: renamed, assigneeActive: true });
  const namesake = await api(request, 'POST', '/api/staff', { name: renamed });
  await api(request, 'PATCH', `/api/requests/${assigned.id}/assignment`, { staffId: namesake.id });
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(prefix);
  await expand(card);
  await card.getByText('Change history', { exact: true }).click();
  await expect(card.getByRole('list', { name: `Change history for ${prefix}` }).getByRole('listitem').first())
    .toContainText(`${renamed} (${person.id.slice(0, 8)}) → ${renamed} (${namesake.id.slice(0, 8)})`);
});

test('Refresh shows staff added, renamed or deactivated by someone else', async ({ page, request }) => {
  const prefix = `staff-refresh-${randomUUID().slice(0, 8)}`;
  await loginApi(request);
  await api(request, 'POST', '/api/requests', { title: prefix, description: 'Staff changed elsewhere' });
  const renamed = await api(request, 'POST', '/api/staff', { name: `${prefix} before` });
  const deactivated = await api(request, 'POST', '/api/staff', { name: `${prefix} leaving` });
  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(prefix);
  const card = requestCard(page, prefix);
  await expand(card);
  const offered = card.getByRole('combobox', { name: `Assigned staff for ${prefix}` }).locator('option', { hasText: prefix });
  await expect(offered).toHaveText([renamed.name, deactivated.name]);

  await api(request, 'PUT', `/api/staff/${renamed.id}`, { name: `${prefix} after` });
  await api(request, 'PATCH', `/api/staff/${deactivated.id}/active`, { active: false });
  await api(request, 'POST', '/api/staff', { name: `${prefix} new` });
  await page.getByRole('button', { name: 'Refresh', exact: true }).click();
  await expect(offered).toHaveText([`${prefix} after`, `${prefix} new`]);
});

test('a staff load that started before a rename does not bring the old name back', async ({ page, request }) => {
  const name = `staff-slow-${randomUUID().slice(0, 8)}`;
  await loginApi(request);
  const person = await api(request, 'POST', '/api/staff', { name });
  const slowLoad = await holdResponse(page, '**/api/staff?limit=100', { times: 1 });
  await loginUi(page);
  await slowLoad.answered;
  await open(page);
  await page.getByRole('searchbox', { name: 'Search staff' }).fill(name);
  const row = staffRow(page, person);
  await row.getByRole('textbox').fill(`${name} renamed`);
  await mutate(page, 'PUT', `/api/staff/${person.id}`, () => row.getByRole('button', { name: 'Save name' }).click());
  slowLoad.release();
  await slowLoad.delivered;
  await expect(page.getByRole('combobox', { name: 'Filter by assigned staff' }).locator(`option[value="${person.id}"]`))
    .toHaveText(`${name} renamed`);
});

test('staff empty, load retry, validation and failed save retain usable drafts', async ({ page, request }) => {
  await loginApi(request);
  await page.route('**/api/staff?*', route => route.fulfill({ status: 503, json: { detail: 'Temporary staff outage' } }));
  await loginUi(page);
  await page.getByText('Manage support staff', { exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Temporary staff outage');
  await page.unroute('**/api/staff?*');
  await page.route('**/api/staff?*', route => route.fulfill({ json: { items: [], nextCursor: null } }));
  await page.getByRole('button', { name: 'Retry loading staff' }).click();
  await expect(page.getByText('No staff records yet.', { exact: true })).toBeVisible();
  await page.unroute('**/api/staff?*');
  await page.getByRole('button', { name: 'Refresh staff' }).click();
  await expect(page.getByText(/^\d+ staff shown/)).toBeVisible();
  const input = page.getByRole('textbox', { name: 'Staff name', exact: true });
  await input.fill('   ');
  await page.getByRole('button', { name: 'Create staff', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('between 1 and 120');
  const name = `staff-retry-${randomUUID().slice(0, 8)}`;
  await input.fill(name);
  await page.route('**/api/staff', route => route.request().method() === 'POST'
    ? route.fulfill({ status: 503, json: { detail: 'Save unavailable' } }) : route.continue());
  await page.getByRole('button', { name: 'Create staff', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Save unavailable');
  await expect(input).toHaveValue(name);
  await expect(page.getByRole('button', { name: 'Create staff', exact: true })).toBeFocused();
  await page.unroute('**/api/staff');

  // The buttons stay focusable while a page loads, so a click then must not save.
  const { promise: held, resolve: release } = Promise.withResolvers();
  await page.route('**/api/staff?*', async route => { await held; await route.continue(); });
  let posts = 0;
  page.on('request', sent => { if (sent.method() === 'POST') posts++; });
  await page.getByRole('button', { name: 'Refresh staff' }).click();
  await page.getByRole('button', { name: 'Create staff', exact: true }).click({ force: true });
  release();
  await expect(page.getByText(/^\d+ staff shown/)).toBeVisible();
  expect(posts).toBe(0);
  await page.unroute('**/api/staff?*');
  const person = await mutate(page, 'POST', '/api/staff', () => page.getByRole('button', { name: 'Create staff', exact: true }).click());
  await expect(staffRow(page, person)).toBeVisible();
  await expect(input).toHaveValue('');
});
