metadata {
    definition(name: 'Repenic RST-2GCCZG', namespace: 'repenic', author: 'Repenic Ltd.') {
        capability 'Actuator'
        capability 'Configuration'
        capability 'Refresh'
        capability 'Switch'
        capability 'EnergyMeter'
        capability 'PowerMeter'
        capability 'VoltageMeasurement'
        capability 'CurrentMeter'

        fingerprint profileId: '0104', endpointId: '01',
                inClusters: '0000,0003,0004,0005,0006,0702,0B04,1000',
                outClusters: '0003,0019', manufacturer: 'Repenic Ltd.', model: 'RST-2GCCZG', controllerType: 'ZGB'
        fingerprint profileId: '0104', endpointId: '01',
                inClusters: '0000,0003,0004,0005,0006,0702,0B04,1000',
                outClusters: '0003,0019', manufacturer: 'Repenic Ltd.', model: 'RST-2GCCZG'
        fingerprint manufacturer: 'Repenic Ltd.', model: 'RST-2GCCZG'
    }

    preferences {
        if (getDataValue('role') == 'outlet') {
            input name: 'startUpOnOff', type: 'enum', title: 'Start Up On Off',
                    options: ['off': 'Off', 'on': 'On', 'toggle': 'Toggle', 'previous': 'Previous state'],
                    defaultValue: 'previous'
        }
    }
}

def installed() {
    if (isChild()) initOutlet()
    else initParent()
}

def deviceTypeUpdated() {
    if (isChild()) {
        ensureCurrentEvent()
    } else {
        runOutletCommands(false)
    }
}

def updated() {
    if (isChild()) {
        writePowerOnPreference(settings.startUpOnOff?.toString())
        publishDerivedCurrent(state.lastPower as Double, state.lastVoltage as Double)
        return
    }
    ensureChildren()
    String value = settings.startUpOnOff?.toString()
    if (value && value != state.appliedPowerOnBehavior) {
        state.appliedPowerOnBehavior = value
        orderedChildren().each { it.writePowerOnPreference(value) }
    }
}

def parse(String description) {
    if (isChild()) {
        parseOutlet(description)
        return
    }
    Integer ep = endpointOf(zigbee.parseDescriptionAsMap(description))
    if (ep == 1 || ep == 2) childFor(ep)?.parse(description)
}

def on() {
    setSwitch('on')
    return []
}

def off() {
    setSwitch('off')
    return []
}

def configure() {
    runOutletCommands(true)
    return []
}

def refresh() {
    runOutletCommands(false)
    return []
}

def sendOutletCommand(Integer ep, Integer command) {
    if (isChild()) return []
    List cmds = zigbee.command(0x0006, command, opts(ep), 0)
    sendHubCommand(new hubitat.device.HubMultiAction(cmds, hubitat.device.Protocol.ZIGBEE))
    return cmds
}

private void sendCmds(List cmds) {
    if (!cmds) return
    sendHubCommand(new hubitat.device.HubMultiAction(cmds.flatten() as List, hubitat.device.Protocol.ZIGBEE))
}

def buildOutletConfigure(Integer ep) {
    if (isChild()) return []
    List cmds = readAllAttributes(ep)
    cmds += [0x0006, 0x0702, 0x0B04].collect { int c ->
        "zdo bind 0x${device.deviceNetworkId} 0x${String.format('%02x', ep)} 0x01 0x${zigbee.convertToHexString(c, 4)} {${device.zigbeeId}} {}"
    }
    cmds += [
            zigbee.configureReporting(0x0006, 0x0000, 0x10, 0, 300, null, opts(ep), 0),
            zigbee.configureReporting(0x0702, 0x0000, 0x25, 1, 300, 1, opts(ep), 0),
            zigbee.configureReporting(0x0B04, 0x0505, 0x21, 10, 300, 1, opts(ep), 0),
            zigbee.configureReporting(0x0B04, 0x0508, 0x21, 10, 300, 1, opts(ep), 0),
            zigbee.configureReporting(0x0B04, 0x050B, 0x29, 10, 300, 1, opts(ep), 0),
    ]
    return delayBetween(cmds.flatten() as List, 100)
}

def buildOutletRefresh(Integer ep) {
    if (isChild()) return []
    return delayBetween(readAllAttributes(ep).flatten() as List, 100)
}

def sendOutletConfigure(Integer ep) {
    if (isChild()) return []
    sendCmds(buildOutletConfigure(ep))
    return []
}

def sendOutletRefresh(Integer ep) {
    if (isChild()) return []
    sendCmds(buildOutletRefresh(ep))
    return []
}

def applyPowerOnPreference(Integer ep, String value) {
    if (isChild()) return []
    List cmds = writePowerOnBehaviorCmd(ep, value)
    if (cmds) sendHubCommand(new hubitat.device.HubMultiAction(cmds, hubitat.device.Protocol.ZIGBEE))
    return cmds
}

def recordSwitch(Integer ep, String value) {
    if (isChild()) return
    Map switches = state.childSwitch ?: [:]
    switches[ep.toString()] = value
    state.childSwitch = switches
    switchEvent(switches.values().any { it == 'on' } ? 'on' : 'off')
}

def recordCurrent(Integer ep, Double value) {
    if (isChild() || value == null) return
    def child = childFor(ep)
    if (!child) return
    child.sendEvent(name: 'current', value: value, unit: 'A',
            descriptionText: "${child.displayName} current is ${value} A (EP${ep})", isStateChange: true)
}

def writePowerOnPreference(String value) {
    if (!value || value == state.appliedPowerOnBehavior) return []
    state.appliedPowerOnBehavior = value
    parent?.applyPowerOnPreference(endpoint(), value)
    return []
}

private void initParent() {
    state.appliedPowerOnBehavior = settings.startUpOnOff?.toString() ?: 'previous'
    state.childSwitch = [:]
    switchEvent('off')
    ensureChildren()
}

private void initOutlet() {
    device.updateDataValue('role', 'outlet')
    resetMeterState()
    state.appliedPowerOnBehavior = settings.startUpOnOff?.toString() ?: 'previous'
    state.lastSwitch = 'off'
    switchEvent('off')
    parent?.recordSwitch(endpoint(), 'off')
}

private void ensureChildren() {
    if (isChild()) return
    [1, 2].each { Integer ep ->
        String dni = childDni(ep)
        def child = getChildDevices()?.find { it.deviceNetworkId == dni }
        if (!child) {
            child = addChildDevice('repenic', 'Repenic RST-2GCCZG', dni, [
                    isComponent    : true,
                    componentName  : "outlet${ep}".toString(),
                    componentLabel : "Outlet ${ep}".toString(),
                    name           : "Outlet ${ep}".toString(),
                    label          : "${device.displayName} Outlet ${ep}".toString(),
            ])
        }
        child.updateDataValue('role', 'outlet')
        child.updateDataValue('endpoint', ep.toString())
    }
}

private def childFor(Integer ep) {
    String dni = childDni(ep)
    def child = getChildDevices()?.find { it.deviceNetworkId == dni }
    if (!child) {
        ensureChildren()
        child = getChildDevices()?.find { it.deviceNetworkId == dni }
    }
    return child
}

private List orderedChildren() {
    return getChildDevices()?.sort { it.deviceNetworkId } ?: []
}

private String childDni(Integer ep) {
    return "${device.deviceNetworkId}-${String.format('%02d', ep)}"
}

private void setSwitch(String value) {
    if (isChild()) {
        notifySwitch(value)
        parent?.sendOutletCommand(endpoint(), value == 'on' ? 1 : 0)
        return
    }
    ensureChildren()
    List children = orderedChildren()
    if (children) {
        children.each { child -> value == 'on' ? child.on() : child.off() }
    } else {
        [1, 2].each { Integer ep ->
            sendOutletCommand(ep, value == 'on' ? 1 : 0)
            recordSwitch(ep, value)
        }
    }
}

private void runOutletCommands(boolean config) {
    if (isChild()) {
        resetMeterState()
        ensureCurrentEvent()
        if (config) parent?.sendOutletConfigure(endpoint())
        else parent?.sendOutletRefresh(endpoint())
        return
    }
    ensureChildren()
    List children = orderedChildren()
    if (children) {
        children.each { child ->
            if (config) child.configure()
            else child.refresh()
        }
    } else {
        [1, 2].each { Integer ep ->
            if (config) sendOutletConfigure(ep)
            else sendOutletRefresh(ep)
        }
    }
}

private void notifySwitch(String value) {
    state.lastSwitch = value
    switchEvent(value)
    parent?.recordSwitch(endpoint(), value)
    if (value == 'off') {
        state.lastPower = 0.0
        parent?.recordCurrent(endpoint(), 0.0)
    } else {
        publishDerivedCurrent(state.lastPower as Double, state.lastVoltage as Double)
    }
}

private void ensureCurrentEvent() {
    if (state.lastPower == null && state.lastVoltage == null) return
    if (device.currentValue('current') == null) parent?.recordCurrent(endpoint(), 0.0)
    else publishDerivedCurrent(state.lastPower as Double, state.lastVoltage as Double)
}

private void resetMeterState() {
    [meterMult: 1, meterDiv: 1, voltMult: 1, voltDiv: 10,
     currentMult: 1, currentDiv: 1000, acMult: 1, acDiv: 1].each { k, v -> state[k] = v }
}

private void parseOutlet(String description) {
    Map m = zigbee.parseDescriptionAsMap(description)
    if (m?.clusterInt == null) return
    Integer ep = endpointOf(m)
    if (ep != null && ep != endpoint()) return
    if (m.clusterInt == 0x0006) {
        allAttrs(m).each { a ->
            if (a.attrInt == 0x0000) handleOnOffReport(hexToLong(a.value))
            else if (a.attrInt == 0x4003) handlePowerOnBehaviorReport(hexToLong(a.value))
        }
    } else if (m.clusterInt == 0x0702) {
        allAttrs(m).each { handleMeteringReport(it.attrInt, hexToLong(it.value)) }
    } else if (m.clusterInt == 0x0B04) {
        allAttrs(m).each { handleElectricalReport(it.attrInt, hexToLong(it.value), it.value) }
    }
}

private void handleOnOffReport(Long raw) {
    if (raw != null) notifySwitch(raw == 0 ? 'off' : 'on')
}

private void handlePowerOnBehaviorReport(Long raw) {
    if (raw == null) return
    String value = powerOnName(raw.intValue())
    if (value && value != settings.startUpOnOff?.toString()) {
        state.appliedPowerOnBehavior = value
        device.updateSetting('startUpOnOff', [value: value, type: 'enum'])
    }
}

private void handleMeteringReport(Integer attr, Long raw) {
    if (raw == null) return
    if (attr == 0x0301) state.meterMult = raw.intValue()
    else if (attr == 0x0302) state.meterDiv = raw.intValue()
    else if (attr == 0x0000) metric('energy', roundTo(raw * scale(state.meterMult, 1d) / scale(state.meterDiv, 1d), 4), 'kWh')
}

private void handleElectricalReport(Integer attr, Long raw, String hex) {
    if (raw == null) return
    if (attr == 0x0600 || attr == 0x0601) {
        if (raw != 0) state[(attr == 0x0600 ? 'voltMult' : 'voltDiv')] = raw.intValue()
        publishVoltage(state.rawVoltage)
    } else if (attr == 0x0602 || attr == 0x0603) {
        if (raw != 0) state[(attr == 0x0602 ? 'currentMult' : 'currentDiv')] = raw.intValue()
        publishCurrent(state.rawCurrent)
    } else if (attr == 0x0604 || attr == 0x0605) {
        if (raw != 0) state[(attr == 0x0604 ? 'acMult' : 'acDiv')] = raw.intValue()
        publishPower(state.rawPower, state.rawPowerHex)
    } else if (attr == 0x050B) {
        state.rawPower = raw
        state.rawPowerHex = hex
        publishPower(raw, hex)
    } else if (attr == 0x0505) {
        publishVoltage(raw)
    } else if (attr == 0x0508) {
        publishCurrent(raw)
    }
}

private void publishVoltage(Long raw) {
    if (raw == null) return
    state.rawVoltage = raw
    Double voltage = roundTo(raw * scale(state.voltMult, 1d) / Math.max(10d, scale(state.voltDiv, 10d)), 2)
    state.lastVoltage = voltage
    metric('voltage', voltage, 'V')
}

private void publishCurrent(Long raw) {
    if (raw == null) return
    state.rawCurrent = raw
    Double current = switchState() == 'off' ? 0.0 :
            roundTo(raw * scale(state.currentMult, 1d) / Math.max(1000d, scale(state.currentDiv, 1000d)), 3)
    parent?.recordCurrent(endpoint(), current)
}

private void publishPower(Long raw, String hex) {
    if (raw == null) return
    state.rawPower = raw
    if (hex != null) state.rawPowerHex = hex
    Long signed = hexToLong(hex ?: state.rawPowerHex, true) ?: (raw > 32767 ? raw - 65536 : raw)
    Double power = roundTo(signed * scale(state.acMult, 1d) / scale(state.acDiv, 1d), 2)
    state.lastPower = power
    metric('power', power, 'W')
    publishDerivedCurrent(power, state.lastVoltage as Double)
}

private void publishDerivedCurrent(Double pValue = null, Double vValue = null) {
    Double p = pValue != null ? pValue : (device.currentValue('power') as Double)
    Double v = vValue != null ? vValue : (device.currentValue('voltage') as Double)
    Double current = switchState() != 'off' && p != null && p > 0 && v != null && v > 0 ? roundTo(p / v, 3) : 0.0
    parent?.recordCurrent(endpoint(), current)
}

private List readAllAttributes(Integer ep) {
    return [
            zigbee.readAttribute(0x0B04, [0x0505, 0x0508, 0x050B], opts(ep), 0),
            zigbee.readAttribute(0x0006, [0x0000, 0x4003], opts(ep), 0),
            zigbee.readAttribute(0x0B04, [0x0600, 0x0601, 0x0602, 0x0603, 0x0604, 0x0605], opts(ep), 0),
            zigbee.readAttribute(0x0702, [0x0301, 0x0302], opts(ep), 0),
            zigbee.readAttribute(0x0702, [0x0000], opts(ep), 0),
    ]
}

private List writePowerOnBehaviorCmd(Integer ep, String value) {
    Integer raw = powerOnValue(value)
    if (raw == null) return []
    return zigbee.writeAttribute(0x0006, 0x4003, 0x30, raw, opts(ep), 0)
}

private void metric(String name, Object value, String unit) {
    sendEvent(name: name, value: value, unit: unit,
            descriptionText: "${device.displayName} ${name} is ${value} ${unit} (${endpointTag()})")
}

private void switchEvent(String value) {
    sendEvent(name: 'switch', value: value, descriptionText: "${device.displayName} is ${value} (${endpointTag()})")
}

private Map opts(Integer ep) {
    return [destEndpoint: ep]
}

private Integer powerOnValue(String value) {
    return ['off': 0, 'on': 1, 'toggle': 2, 'previous': 255][value?.toLowerCase()]
}

private String powerOnName(Integer raw) {
    return [0: 'off', 1: 'on', 2: 'toggle', 3: 'previous', 255: 'previous'][raw]
}

private boolean isChild() {
    return device.getDataValue('role') == 'outlet' || dniSuffix() in ['1', '2', '01', '02']
}

private Integer endpoint() {
    return (device.getDataValue('endpoint') ?: dniSuffix() ?: '1') as Integer
}

private String endpointTag() {
    return isChild() ? "EP${endpoint()}" : 'EP1+2'
}

private String switchState() {
    return state.lastSwitch ?: (device.currentValue('switch') as String)
}

private String dniSuffix() {
    String dni = device.deviceNetworkId ?: ''
    int i = dni.lastIndexOf('-')
    return i >= 0 ? dni.substring(i + 1) : ''
}

private Integer attrIntOf(Map attr) {
    if (!attr) return null
    if (attr.attrInt != null) return attr.attrInt as Integer
    if (attr.attrId != null) return Integer.parseInt(attr.attrId.toString(), 16)
    return null
}

private List allAttrs(Map descMap) {
    List attrs = [[attrInt: attrIntOf(descMap), value: descMap.value]]
    (descMap.additionalAttrs ?: []).each { e -> attrs << [attrInt: attrIntOf(e), value: e.value] }
    return attrs.findAll { it.attrInt != null && it.value != null }
}

private Integer endpointOf(Map descMap) {
    String text = (descMap?.endpointId ?: descMap?.endpoint)?.toString()
    if (!text) return null
    if (text.startsWith('0x') || text.startsWith('0X')) text = text.substring(2)
    try {
        return Integer.parseInt(text, 16)
    } catch (NumberFormatException ignored) {
        return null
    }
}

private Long hexToLong(String hex, boolean signed = false) {
    if (!hex) return null
    String text = hex.startsWith('0x') ? hex.substring(2) : hex
    BigInteger n = new BigInteger(text, 16)
    if (signed) {
        int bits = text.length() * 4
        if (bits < 64 && n.testBit(bits - 1)) n = n.subtract(BigInteger.ONE.shiftLeft(bits))
    }
    return n.longValue()
}

private double scale(def value, double fallback) {
    if (value == null) return fallback
    double n = value as Double
    return n == 0d ? fallback : n
}

private double roundTo(double v, int digits = 2) {
    double f = Math.pow(10, digits)
    return Math.round(v * f) / f
}
