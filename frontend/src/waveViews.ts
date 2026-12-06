import type { Action, Field, View } from './inboundViews'

const read='wave.read', create='wave.create', plan='wave.plan', release='wave.release', hold='wave.hold'
const cancel='wave.cancel', manage='wave.template'
const f=(name:string,label:string,type?:Field['type'],optional=false):Field=>({name,label,type,optional})
const opt=(name:string,label:string,reference:string,optional=false):Field=>({name,label,reference,optional})
const choice=(name:string,label:string,...choices:string[]):Field=>({name,label,choices,initial:choices[0]})
const note=f('notes','Notes','textArea')
const states=['DRAFT','PLANNED','PLAN_FAILED','RELEASE_FAILED']
const workflow=[...states,'HELD','RELEASED','CANCELLED']
const view=(path:string,title:string,columns:string[],primary=true):View=>({path,title,columns,primary,permission:read,detail:true})
const act=(label:string,permission:string,route:string,states?:string[],fields?:Field[]):Action=>({label,permission,route,states,fields})
const revision=(label:string,route:string,fields:Field[]):Action=>({label,permission:manage,route,method:'PUT',match:'revision',fields})
const waveFields=[
  opt('templateId','Wave template','templates',true),opt('strategyId','Allocation strategy','strategies',true),
  opt('policyId','Release policy','policies',true),{...note,optional:true},
]
export const strategyFields:Field[]=[
  f('code','Strategy code'),choice('ordering','Stock order','FEFO','FIFO','LOCATION'),
  choice('packaging','Picking preference','EACH','CASE','PALLET','MIXED'),f('preferPickFace','Prefer pick faces','flag'),
  f('consolidate','Consolidate source locations','flag'),
  {name:'rules',label:'Zone rule',type:'lines',optional:true,children:[
    opt('zoneId','Zone','zones'),f('allowed','Allow this zone','flag'),f('priority','Zone priority','quantity'),
  ]},
]
export const policyFields:Field[]=[
  f('code','Policy code'),f('allowPartial','Allow partial release','flag'),
  choice('shortageAction','Shortage handling','BLOCK','LEAVE_OPEN','BACKORDER'),f('requirePickFace','Require pick face','flag'),
  f('reservationMinutes','Reservation lifetime in minutes','quantity'),f('allowReleasedCancel','Allow released cancellation','flag'),
  opt('backorderReasonId','Backorder reason','reason-codes',true),
]
const templateFields:Field[]=[
  f('code','Template code'),opt('strategyId','Allocation strategy','strategies'),opt('policyId','Release policy','policies'),
  f('maxOrders','Maximum orders','quantity'),f('maxLines','Maximum lines','quantity'),f('maxUnits','Maximum base units','quantity',true),
  f('maxWeightG','Maximum weight in grams','quantity',true),f('maxVolumeMm3','Maximum volume in cubic millimeters','quantity',true),
  f('orderType','Order type code',undefined,true),f('route','Route code',undefined,true),f('eventCode','Seasonal event code',undefined,true),
  f('destination','Destination code',undefined,true),f('priority','Order priority code',undefined,true),
  f('requestedShipDate','Requested ship date','date',true),f('lateShipDate','Late ship date','date',true),
  f('startDays','Planning window start in days','quantity'),f('endDays','Planning window end in days','quantity'),
]
export const faceFields=[f('pickFace','Eligible pick face','flag'),f('strategyPriority','Allocation priority','quantity')]
const referenceLines:Field={ name:'lines',label:'Order line',type:'lines',
  children:[opt('lineId','Open order line','order-lines'),f('quantity','Selected base quantity','quantity')],
}
const referenceOrders:Field={ name:'orderIds',label:'Order',type:'lines',flatten:'orderId',
  children:[opt('orderId','Open order','eligible-orders')],
}
const releaseAction:Action={
  ...act('Confirm wave release',release,'waves/{id}/release',['PLANNED'],[
    f('planVersion','Selected plan version','quantity'),f('confirmed','I authorize reservations and pick task creation','flag'),
  ]),idempotent:true,
}
const cancelAction:Action={...act('Cancel wave',cancel,'waves/{id}/cancel',[...states,'HELD','RELEASED'],[note]),idempotent:true}
const columns=['code','status','order_count','line_count','plan_version','planned_quantity','shortage_quantity','ready_tasks']
const filters=['PLAN_INPUT_INVALID','NO_RELEASABLE_PLAN','RELEASE_FAILED']
export const waveViews:View[]=[
  {...view('dashboard','Wave Dashboard',['status','wave_count','ready_tasks','reservation_alerts']),detail:false,
    related:['planner','strategies','policies','pick-locations','diagnostics']},
  view('planner','Wave Planner',[]),
  {...view('templates','Wave Templates',['code','revision','strategy_id','policy_id','max_orders','max_lines','max_units']),
    create:revision('Create wave template','templates',templateFields),
    actions:[revision('Revise wave template','templates',templateFields)], related:['selection-rules','strategies','policies','pick-locations']},
  {...view('waves','Wave Details',columns), filters:workflow, related:['members','demand','demand-summary','plans','shortages','release','history'],
    creates:[
      {...act('Create template wave',create,'waves',undefined,[f('code','Wave code'),opt('templateId','Wave template','templates'),
        {name:'autoSelect',label:'Select from template',type:'flag',hidden:true,initial:true},{...note,optional:true}]),
      match:false,idempotent:true},
      {...act('Create empty wave',create,'waves',undefined,[f('code','Wave code'),...waveFields]),match:false,idempotent:true},
    ],
    actions:[
      {...act('Change wave setup',create,'waves/{id}',states,waveFields),method:'PUT'},
      act('Add orders',create,'waves/{id}/demand',states,[referenceOrders]),
      act('Add line demand',create,'waves/{id}/demand',states,[referenceLines]),
      act('Plan or replan wave',plan,'waves/{id}/plan',states),
      act('Hold wave',hold,'waves/{id}/hold',states,[note]),
      act('Resume wave',hold,'waves/{id}/resume',['HELD'],[note]),cancelAction,
    ]},
  {...view('plans','Allocation Preview',['wave_id','plan_version','planned_quantity','shortage_quantity','weight_g','volume_mm3','planning_date','status']),
    related:['plan-details','candidates','shortages','replenishment']},
  {...view('allocations','Allocation Details',['wave_id','line_id','source_location','lpn_code','quantity','picking_method','reservation_id',
    'reservation_status','expires_at','active']),related:['tasks']},
  {...view('shortages','Wave Shortages',['wave_id','plan_id','order_code','item_code','quantity','base_uom','shortage_code','disposition']),
    related:['replenishment']},
  view('replenishment','Replenishment Requirements',['wave_id','plan_id','item_code','reserve_quantity','base_uom','status']),
  {...view('release','Wave Release',columns),parent:'waves',filters:workflow,actions:[releaseAction,cancelAction],related:['releases','release-attempts']},
  {...view('monitor','Wave Monitor',[...columns,'reservation_alerts','updated_at']),parent:'waves',filters:workflow,
    related:['tasks','allocations','exceptions','history','diagnostics']},
  {...view('exceptions','Wave Exceptions',['wave_id','diagnostic_code','detail','created_at','correlation_id']),filters},
  view('history','Wave History',['wave_id','action','previous_status','status','wave_version','actor_id','created_at','correlation_id']),
  {...view('strategies','Allocation Strategies',['code','revision','ordering','packaging','prefer_pick_face','consolidate'],false),
    create:revision('Create allocation strategy','strategies',strategyFields),
    actions:[revision('Revise allocation strategy','strategies',strategyFields)],related:['allocation-rules']},
  {...view('policies','Release Policies',['code','revision','allow_partial','shortage_action','require_pick_face','reservation_minutes'],false),
    create:revision('Create release policy','policies',policyFields),actions:[revision('Revise release policy','policies',policyFields)]},
  {...view('pick-locations','Pick Locations',['location_code','revision','pick_face','strategy_priority'],false),
    create:{...revision('Configure pick location','pick-locations/{id}',[opt('locationId','Storage location','locations'),...faceFields]),
      routeField:'locationId'},
    actions:[revision('Revise pick location','pick-locations/{id}',faceFields)]},
  view('selection-rules','Template Selection Rules',['order_type','route_code','event_code','destination_code','priority','start_days','end_days'],false),
  view('allocation-rules','Zone Rules',['zone_id','allowed','priority','strategy_id'],false),
  view('members','Wave Order Membership',['wave_id','order_code','created_at'],false),
  {...view('demand','Selected Line Demand',['wave_id','order_code','line_reference','item_code','quantity','base_uom','status'],false),
    actions:[{...act('Remove line demand',create,'waves/{waveId}/demand/{id}',states),method:'DELETE',match:'wave_version'}]},
  view('demand-summary','Wave Demand Summary',['wave_id','item_code','base_uom','quantity'],false),
  view('plan-details','Planned Line Demand',['plan_id','order_code','item_code','quantity','planned_quantity','base_uom'],false),
  view('candidates','Allocation Candidates',['plan_id','request_id','rank','source_location','lpn_code','lot_code','observed_available',
    'selected_quantity','picking_method','decision_code'],false),
  view('releases','Release Records',['wave_id','plan_id','status','created_at','correlation_id'],false),
  view('release-attempts','Release Attempts',['wave_id','plan_version','success','detail','created_at','correlation_id'],false),
  view('tasks','Pick Tasks',['wave_id','task_id','line_id','source_location','lpn_code','quantity','base_uom','picking_method',
    'reservation_id','effective_status'],false),
  {...view('diagnostics','Wave Diagnostics',['wave_code','diagnostic_code','reference_id','detail','observed_at','correlation_id'],false),
    permission:'wave.diagnostics'},
]
