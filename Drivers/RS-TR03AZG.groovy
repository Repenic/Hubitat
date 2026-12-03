/*
 * Repenic RS-TR03AZG Zigbee driver
 * onOff (no power-on behavior), electricityMeter, and custom cluster
 * 0xE00B attr 0x0000 (ENUM8): load=0, remote=1.
 */

metadata {
    definition(name: 'Repenic RS-TR03AZG', namespace: 'repenic', author: 'Repenic Ltd.') {
        capability 'Configuration'
        capability 'Refresh'
        capability 'Switch'
        capability 'EnergyMeter'
        capability 'PowerMeter'
        capability 'VoltageMeasurement'
        capability 'CurrentMeter'

        attribute 'remoteMode', 'ENUM', ['load', 'remote']

        fingerprint profileId: '0104', endpointId: '01',
                inClusters: '0000,0003,0004,0005,0006,0702,0B04,1000,E00B',
                outClusters: '0003,0019', manufacturer: 'Repenic Ltd.', model: 'RS-T03AZG', controllerType: 'ZGB'
        fingerprint profileId: '0104', endpointId: '01',
                inClusters: '0000,0003,0004,0005,0006,0702,0B04,1000,E00B',
                outClusters: '0003,0019', manufacturer: 'Repenic Ltd.', model: 'RS-R03AZG', controllerType: 'ZGB'
    }

    preferences {
        input name: 'remoteMode', type: 'enum', title: 'Remote controller mode',
                description: 'with load or remote only',
                options: ['load': 'load', 'remote': 'remote'], defaultValue: 'load'
    }
}

// Lifecycle

def installed() {
    state.meterMult = 1
    state.meterDiv = 1
    state.acMult = 1
    state.acDiv = 1
    sendEvent(name: 'switch', value: 'off')
    sendEvent(name: 'remoteMode', value: 'load')
}

def updated() {
    String mode = normalizeRemoteMode(settings.remoteMode)
    if (mode) {
        List cmds = writeRemoteModeCmd(mode)
        sendHubCommand(new hubitat.device.HubMultiAction(cmds, hubitat.device.Protocol.ZIGBEE))
    }
}

// Parse

def parse(String description) {
    def descMap = zigbee.parseDescriptionAsMap(description)
    if (descMap?.clusterInt == null) { return }

    switch (descMap.clusterInt) {
        case 0x0006:
            if (attrIntOf(descMap) == 0x0000) { handleOnOffReport(hexToLong(descMap.value)) }
            break
        case 0x0702:
            allAttrs(descMap).each { m -> handleMeteringReport(m.attrInt, hexToLong(m.value)) }
            break
        case 0x0B04:
            allAttrs(descMap).each { m -> handleElectricalReport(m.attrInt, hexToLong(m.value)) }
            break
        case 0xE00B:
            if (attrIntOf(descMap) == 0x0000) { handleRemoteModeReport(hexToLong(descMap.value)) }
            break
        default:
            break
    }
}

// Report handlers

private void handleOnOffReport(Long raw) {
    if (raw == null) { return }
    String value = raw == 0 ? 'off' : 'on'
    String desc = "${device.displayName} is ${value}"
    sendEvent(name: 'switch', value: value, descriptionText: desc)
}

private void handleMeteringReport(Integer attrId, Long raw) {
    if (raw == null) { return }
    switch (attrId) {
        case 0x0301:
            state.meterMult = raw.intValue()
            break
        case 0x0302:
            state.meterDiv = raw.intValue()
            break
        case 0x0000:
            Double mult = (state.meterMult ?: 1) as Double
            Double div = (state.meterDiv ?: 1) as Double
            Double energy = roundTo(raw * mult / div, 4)
            String desc = "${device.displayName} energy is ${energy} kWh"
            sendEvent(name: 'energy', value: energy, unit: 'kWh', descriptionText: desc)
            break
    }
}

private void handleElectricalReport(Integer attrId, Long raw) {
    if (raw == null) { return }
    Double mult = (state.acMult ?: 1) as Double
    Double div = (state.acDiv ?: 1) as Double
    switch (attrId) {
        case 0x0604:
            state.acMult = raw.intValue()
            break
        case 0x0605:
            state.acDiv = raw.intValue()
            break
        case 0x050B: // activePower (signed)
            Long signed = raw > 32767 ? raw - 65536 : raw
            Double power = roundTo(signed * mult / div, 2)
            String powerDesc = "${device.displayName} power is ${power} W"
            sendEvent(name: 'power', value: power, unit: 'W', descriptionText: powerDesc)
            break
        case 0x0505: // rmsVoltage
            Double voltage = roundTo(raw * mult / div, 2)
            String voltageDesc = "${device.displayName} voltage is ${voltage} V"
            sendEvent(name: 'voltage', value: voltage, unit: 'V', descriptionText: voltageDesc)
            break
        case 0x0508: // rmsCurrent
            Double current = roundTo(raw * mult / div, 3)
            String currentDesc = "${device.displayName} current is ${current} A"
            sendEvent(name: 'current', value: current, unit: 'A', descriptionText: currentDesc)
            break
    }
}

private void handleRemoteModeReport(Long raw) {
    if (raw == null) { return }
    String mode = raw.intValue() == 0 ? 'load' : (raw.intValue() == 1 ? 'remote' : null)
    if (mode == null) { return }
    String desc = "${device.displayName} remote mode is ${mode}"
    sendEvent(name: 'remoteMode', value: mode, descriptionText: desc)
}

// Commands

def on() {
    String desc = "${device.displayName} is on"
    sendEvent(name: 'switch', value: 'on', descriptionText: desc)
    zigbee.on()
}

def off() {
    String desc = "${device.displayName} is off"
    sendEvent(name: 'switch', value: 'off', descriptionText: desc)
    zigbee.off()
}

// Configure / refresh

def configure() {
    List cmds = []
    [0x0006, 0x0702, 0x0B04, 0xE00B].each { c ->
        cmds << "zdo bind 0x${device.deviceNetworkId} 0x${device.endpointId} 1 0x${zigbee.convertToHexString(c, 4)} {${device.zigbeeId}} {}"
    }
    cmds += [
        zigbee.configureReporting(0x0006, 0x0000, 0x10, 0, 300, null, [:], 0),   // onOff
        zigbee.configureReporting(0x0702, 0x0000, 0x25, 1, 300, 1, [:], 0),      // energy
        zigbee.configureReporting(0x0B04, 0x0505, 0x21, 10, 300, 1, [:], 0),     // voltage
        zigbee.configureReporting(0x0B04, 0x0508, 0x21, 10, 300, 1, [:], 0),     // current
        zigbee.configureReporting(0x0B04, 0x050B, 0x29, 10, 300, 1, [:], 0),     // power
        zigbee.configureReporting(0xE00B, 0x0000, 0x30, 0, 300, null, [:], 0),   // remoteMode (ENUM8)
    ]
    cmds += readAllAttributes()
    String mode = normalizeRemoteMode(settings.remoteMode)
    if (mode) {
        cmds += writeRemoteModeCmd(mode)
    }
    return delayBetween(cmds.flatten() as List, 250)
}

def refresh() {
    return delayBetween(readAllAttributes().flatten() as List, 200)
}

private List readAllAttributes() {
    [
        zigbee.readAttribute(0x0702, [0x0301, 0x0302]),
        zigbee.readAttribute(0x0B04, [0x0604, 0x0605]),
        zigbee.readAttribute(0x0006, [0x0000]),
        zigbee.readAttribute(0x0702, [0x0000]),
        zigbee.readAttribute(0x0B04, [0x0505, 0x0508, 0x050B]),
        zigbee.readAttribute(0xE00B, [0x0000]),
    ]
}

// Helpers

private List writeRemoteModeCmd(String mode) {
    zigbee.writeAttribute(0xE00B, 0x0000, 0x30, mode == 'load' ? 0 : 1)
}

private String normalizeRemoteMode(value) {
    String v = value?.toString()?.toLowerCase()
    return (v == 'load' || v == 'remote') ? v : null
}

private Integer attrIntOf(Map attr) {
    if (attr.attrInt != null) { return attr.attrInt as Integer }
    if (attr.attrId != null) { return Integer.parseInt(attr.attrId.toString(), 16) }
    return null
}

private List allAttrs(Map descMap) {
    List attrs = [[attrInt: attrIntOf(descMap), value: descMap.value]]
    (descMap.additionalAttrs ?: []).each { e ->
        attrs << [attrInt: attrIntOf(e), value: e.value]
    }
    attrs.findAll { it.attrInt != null && it.value != null }
}

private hexToLong(String hex) {
    if (hex == null) { return null }
    try {
        return Long.parseLong(hex, 16)
    } catch (NumberFormatException e) {
        return null
    }
}

private double roundTo(double v, int digits = 2) {
    double f = Math.pow(10, digits)
    Math.round(v * f) / f
}
